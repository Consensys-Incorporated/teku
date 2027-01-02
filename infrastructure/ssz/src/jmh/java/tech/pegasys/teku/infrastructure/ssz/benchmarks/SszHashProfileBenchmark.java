/*
 * Copyright (c) 2026 Consensys Incorporated. All rights reserved.
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not use this file except in compliance with
 * the License. You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed on
 * an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */

package tech.pegasys.teku.infrastructure.ssz.benchmarks;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszMutableUInt64List;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64List;
import tech.pegasys.teku.infrastructure.ssz.containers.Container8;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema8;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBit;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszUInt64ListSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * SSZ workloads whose cost depends on the Merkle hash: beacon-state-shaped lists, rooted from
 * scratch and after a partial update, plus (de)serialization, which builds the chunked tree.
 *
 * <p>Uses only SSZ API that exists before and after the hash-profile change, so the same source
 * runs on unmodified Teku (the legacy baseline) and on the prototype under each {@code
 * teku.ssz.hash} profile. The data is seeded, so every build hashes the same values.
 *
 * <ul>
 *   <li>{@code uint64List*}: a balances-like {@code List[uint64, 2**40]}. 8-byte elements pack 4
 *       per SHA-256 chunk and 6 per Keccak-384 chunk.
 *   <li>{@code bytes32List*}: a roots-like {@code List[Bytes32, 2**24]}. One element per chunk in
 *       both profiles, so Keccak-384 hashes the same number of nodes with 16 zero bytes of padding
 *       per leaf.
 *   <li>{@code validatorList*}: a registry-like list of 8-field containers (Bytes48, Bytes32, bit,
 *       5 x uint64): 8 field chunks and a Bytes48 subtree per element.
 * </ul>
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class SszHashProfileBenchmark {

  private static final SszUInt64ListSchema<SszUInt64List> UINT64_LIST_SCHEMA =
      SszUInt64ListSchema.create(1L << 40);
  private static final SszListSchema<SszBytes32, ? extends SszList<SszBytes32>>
      BYTES32_LIST_SCHEMA = SszListSchema.create(SszPrimitiveSchemas.BYTES32_SCHEMA, 1L << 24);
  private static final SszByteVectorSchema<SszByteVector> BYTES48_SCHEMA =
      SszByteVectorSchema.create(48);
  private static final ContainerSchema8<
          ValidatorLike,
          SszByteVector,
          SszBytes32,
          SszUInt64,
          SszBit,
          SszUInt64,
          SszUInt64,
          SszUInt64,
          SszUInt64>
      VALIDATOR_SCHEMA =
          ContainerSchema8.create(
              BYTES48_SCHEMA,
              SszPrimitiveSchemas.BYTES32_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA,
              SszPrimitiveSchemas.BIT_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA,
              SszPrimitiveSchemas.UINT64_SCHEMA,
              ValidatorLike::new);
  private static final SszListSchema<ValidatorLike, ? extends SszList<ValidatorLike>>
      VALIDATOR_LIST_SCHEMA = SszListSchema.create(VALIDATOR_SCHEMA, 1L << 40);

  /** Element count of every list. */
  @Param({"16384", "262144"})
  public int count;

  Bytes uint64ListSsz;
  Bytes bytes32ListSsz;
  Bytes validatorListSsz;
  SszUInt64List hashedUInt64List;
  SszList<ValidatorLike> validatorList;
  int[] updateIndices;
  long[] updateValues;

  @Setup(Level.Trial)
  public void setUp() {
    final Random random = new Random(42);

    final List<SszUInt64> balances = new ArrayList<>(count);
    final List<SszBytes32> roots = new ArrayList<>(count);
    final List<ValidatorLike> validators = new ArrayList<>(count);
    for (int i = 0; i < count; i++) {
      balances.add(SszUInt64.of(UInt64.valueOf(32_000_000_000L + random.nextInt(1_000_000_000))));
      roots.add(SszBytes32.of(randomBytes32(random)));
      final byte[] pubkey = new byte[48];
      random.nextBytes(pubkey);
      validators.add(
          VALIDATOR_SCHEMA.createFromFieldValues(
              List.of(
                  BYTES48_SCHEMA.fromBytes(Bytes.wrap(pubkey)),
                  SszBytes32.of(randomBytes32(random)),
                  SszUInt64.of(UInt64.valueOf(32_000_000_000L)),
                  SszBit.of(false),
                  SszUInt64.of(UInt64.valueOf(random.nextInt(100_000))),
                  SszUInt64.of(UInt64.valueOf(random.nextInt(100_000))),
                  SszUInt64.of(UInt64.MAX_VALUE),
                  SszUInt64.of(UInt64.MAX_VALUE))));
    }
    uint64ListSsz = UINT64_LIST_SCHEMA.createFromElements(balances).sszSerialize();
    bytes32ListSsz = BYTES32_LIST_SCHEMA.createFromElements(roots).sszSerialize();
    validatorList = VALIDATOR_LIST_SCHEMA.createFromElements(validators);
    validatorListSsz = validatorList.sszSerialize();

    hashedUInt64List = UINT64_LIST_SCHEMA.sszDeserialize(uint64ListSsz);
    final int rootSize = hashedUInt64List.hashTreeRoot().size();
    final int expectedRootSize =
        "keccak384".equalsIgnoreCase(System.getProperty("teku.ssz.hash")) ? 48 : 32;
    if (rootSize != expectedRootSize) {
      throw new IllegalStateException(
          "Root is " + rootSize + " bytes, expected " + expectedRootSize + " for teku.ssz.hash");
    }

    // 1% of the balances, as in an epoch's reward and penalty updates to part of the registry
    final int updates = Math.max(1, count / 100);
    updateIndices = new int[updates];
    updateValues = new long[updates];
    for (int i = 0; i < updates; i++) {
      updateIndices[i] = random.nextInt(count);
      updateValues[i] = 31_000_000_000L + random.nextInt(2_000_000_000);
    }
  }

  private static Bytes32 randomBytes32(final Random random) {
    final byte[] bytes = new byte[32];
    random.nextBytes(bytes);
    return Bytes32.wrap(bytes);
  }

  // Freshly deserialized lists, rebuilt before every call, so hashTreeRoot computes every node
  // instead of returning a cached root. Each benchmark rebuilds only the list it roots.

  @State(Scope.Thread)
  public static class UnhashedUInt64List {
    SszUInt64List list;

    @Setup(Level.Invocation)
    public void setUp(final SszHashProfileBenchmark data) {
      list = UINT64_LIST_SCHEMA.sszDeserialize(data.uint64ListSsz);
    }
  }

  @State(Scope.Thread)
  public static class UnhashedBytes32List {
    SszList<SszBytes32> list;

    @Setup(Level.Invocation)
    public void setUp(final SszHashProfileBenchmark data) {
      list = BYTES32_LIST_SCHEMA.sszDeserialize(data.bytes32ListSsz);
    }
  }

  @State(Scope.Thread)
  public static class UnhashedValidatorList {
    SszList<ValidatorLike> list;

    @Setup(Level.Invocation)
    public void setUp(final SszHashProfileBenchmark data) {
      list = VALIDATOR_LIST_SCHEMA.sszDeserialize(data.validatorListSsz);
    }
  }

  @Benchmark
  public Bytes uint64ListRoot(final UnhashedUInt64List unhashed) {
    return unhashed.list.hashTreeRoot();
  }

  @Benchmark
  public Bytes bytes32ListRoot(final UnhashedBytes32List unhashed) {
    return unhashed.list.hashTreeRoot();
  }

  @Benchmark
  public Bytes validatorListRoot(final UnhashedValidatorList unhashed) {
    return unhashed.list.hashTreeRoot();
  }

  /** Updates 1% of an already hashed list and re-roots it: only the touched paths rehash. */
  @Benchmark
  public Bytes uint64ListUpdateAndRoot() {
    final SszMutableUInt64List mutable = hashedUInt64List.createWritableCopy();
    for (int i = 0; i < updateIndices.length; i++) {
      mutable.setElement(updateIndices[i], UInt64.valueOf(updateValues[i]));
    }
    return mutable.commitChanges().hashTreeRoot();
  }

  @Benchmark
  public SszUInt64List uint64ListDeserialize() {
    return UINT64_LIST_SCHEMA.sszDeserialize(uint64ListSsz);
  }

  @Benchmark
  public SszList<ValidatorLike> validatorListDeserialize() {
    return VALIDATOR_LIST_SCHEMA.sszDeserialize(validatorListSsz);
  }

  @Benchmark
  public Bytes validatorListSerialize() {
    return validatorList.sszSerialize();
  }

  /** A container shaped like the beacon chain's {@code Validator}. */
  public static class ValidatorLike
      extends Container8<
          ValidatorLike,
          SszByteVector,
          SszBytes32,
          SszUInt64,
          SszBit,
          SszUInt64,
          SszUInt64,
          SszUInt64,
          SszUInt64> {

    ValidatorLike(
        final ContainerSchema8<
                ValidatorLike,
                SszByteVector,
                SszBytes32,
                SszUInt64,
                SszBit,
                SszUInt64,
                SszUInt64,
                SszUInt64,
                SszUInt64>
            schema,
        final TreeNode backingNode) {
      super(schema, backingNode);
    }
  }
}
