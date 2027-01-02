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

import java.security.MessageDigest;
import java.security.Provider;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Cost of one Merkle node: hashing two child roots into a parent root, for each candidate hash.
 *
 * <p>The input is two digests, so 64 bytes for 32-byte hashes and 96 bytes for 48-byte hashes. All
 * of them take one compression or permutation call. {@code KECCAK-384} is what the {@code
 * keccak384} SSZ hash profile uses (BouncyCastle, pure Java). {@code SHA3-384} has the same
 * permutation count, through the JDK provider, which can use CPU intrinsics, so the pair separates
 * the cost of the algorithm from the cost of the implementation. {@code SHA-256} is the JDK
 * provider Teku uses for SSZ today.
 *
 * <p>Independent of the {@code teku.ssz.hash} profile, so it runs the same on every build.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class MerkleNodeHashBenchmark {

  private static final Provider BOUNCY_CASTLE = new BouncyCastleProvider();

  @Param({"SHA-256/SUN", "KECCAK-256/BC", "KECCAK-384/BC", "SHA3-384/SUN"})
  public String algorithm;

  private MessageDigest digest;
  private byte[] left;
  private byte[] right;

  @Setup
  public void setUp() throws Exception {
    final String[] parts = algorithm.split("/", -1);
    digest =
        parts[1].equals("BC")
            ? MessageDigest.getInstance(parts[0], BOUNCY_CASTLE)
            : MessageDigest.getInstance(parts[0], parts[1]);
    final Random random = new Random(1);
    left = new byte[digest.getDigestLength()];
    right = new byte[digest.getDigestLength()];
    random.nextBytes(left);
    random.nextBytes(right);
  }

  @Benchmark
  public byte[] parentOfTwoChildren() {
    digest.update(left);
    digest.update(right);
    return digest.digest();
  }
}
