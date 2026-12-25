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

package tech.pegasys.teku.spec.datastructures.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static tech.pegasys.teku.spec.SpecMilestone.GLOAS;
import static tech.pegasys.teku.spec.SpecMilestone.HEZE;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.units.bigints.UInt256;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.datatypes.BlobGas;
import org.hyperledger.besu.datatypes.Hash;
import org.hyperledger.besu.datatypes.LogsBloomFilter;
import org.hyperledger.besu.datatypes.Wei;
import org.hyperledger.besu.ethereum.core.BlockHeader;
import org.hyperledger.besu.ethereum.core.Difficulty;
import org.hyperledger.besu.ethereum.mainnet.BodyValidation;
import org.hyperledger.besu.ethereum.mainnet.MainnetBlockHeaderFunctions;
import org.hyperledger.besu.ethereum.rlp.BytesValueRLPOutput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.ExecutionPayloadGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

@TestSpecContext(milestone = {GLOAS, HEZE})
class ExecutionPayloadBlockHashCalculatorTest {

  private static final UInt64 SLOT = UInt64.valueOf(12);
  private static final UInt64 GAS_LIMIT = UInt64.valueOf(30_000_000);
  private static final UInt64 TIMESTAMP = UInt64.valueOf(1_234_567);
  private static final Bytes EMPTY_BLOCK_ACCESS_LIST = createEmptyBlockAccessList();
  private static final Bytes32 PARENT_BEACON_BLOCK_ROOT = Bytes32.repeat((byte) 0x11);
  // either side of the signed long range, and the top of the uint64 range
  private static final List<UInt64> UINT64_BOUNDARY_VALUES =
      List.of(
          UInt64.valueOf(Long.MAX_VALUE), UInt64.fromLongBits(Long.MIN_VALUE), UInt64.MAX_VALUE);

  private Spec spec;
  private SchemaDefinitionsGloas schemaDefinitions;

  @BeforeEach
  void setUp(final SpecContext specContext) {
    spec = specContext.getSpec();
    schemaDefinitions = SchemaDefinitionsGloas.required(spec.atSlot(SLOT).getSchemaDefinitions());
  }

  @TestTemplate
  void computeGloasBlockHashChangesWhenPayloadBodyChanges() {
    final ExecutionRequests executionRequests =
        schemaDefinitions.getExecutionRequestsSchema().createBuilder().build();
    final ExecutionPayload payload = createExecutionPayload(Bytes32.ZERO, Bytes32.ZERO);
    final ExecutionPayloadEnvelope envelope = createEnvelope(payload, executionRequests);

    final Bytes32 originalBlockHash =
        ExecutionPayloadBlockHashCalculator.computeGloasBlockHash(
            envelope, spec.getExecutionRequestsDataCodec(SLOT));

    final ExecutionPayload tamperedPayload =
        createExecutionPayload(Bytes32.ZERO.not(), Bytes32.ZERO);
    final ExecutionPayloadEnvelope tamperedEnvelope =
        createEnvelope(tamperedPayload, executionRequests);

    assertThat(
            ExecutionPayloadBlockHashCalculator.computeGloasBlockHash(
                tamperedEnvelope, spec.getExecutionRequestsDataCodec(SLOT)))
        .isNotEqualTo(originalBlockHash);
  }

  @TestTemplate
  void hezeBlockHashCommitsToBothPqRequestTypes() {
    assumeTrue(schemaDefinitions.toVersionHeze().isPresent());
    final SchemaDefinitionsHeze hezeSchemas = SchemaDefinitionsHeze.required(schemaDefinitions);
    final DataStructureUtil data = new DataStructureUtil(spec);
    final ExecutionRequests original = schemaDefinitions.getExecutionRequestsSchema().getDefault();
    final ExecutionRequests validatorRequests =
        schemaDefinitions
            .getExecutionRequestsSchema()
            .createBuilder()
            .validatorPqRegistrations(
                () ->
                    List.of(
                        hezeSchemas
                            .getValidatorPqRegistrationRequestSchema()
                            .create(
                                data.randomEth1Address(),
                                data.randomPublicKey(),
                                data.randomBytes(80),
                                0)))
            .build();
    final ExecutionRequests builderRequests =
        schemaDefinitions
            .getExecutionRequestsSchema()
            .createBuilder()
            .builderPqRegistrations(
                () ->
                    List.of(
                        hezeSchemas
                            .getBuilderPqRegistrationRequestSchema()
                            .create(
                                data.randomEth1Address(),
                                data.randomPublicKey(),
                                data.randomBytes(40))))
            .build();
    final ExecutionPayload payload = createExecutionPayload(Bytes32.ZERO, Bytes32.ZERO);
    final Bytes32 originalHash =
        ExecutionPayloadBlockHashCalculator.computeGloasBlockHash(
            createEnvelope(payload, original), spec.getExecutionRequestsDataCodec(SLOT));

    for (final ExecutionRequests requests : List.of(validatorRequests, builderRequests)) {
      assertThat(
              ExecutionPayloadBlockHashCalculator.computeGloasBlockHash(
                  createEnvelope(payload, requests), spec.getExecutionRequestsDataCodec(SLOT)))
          .isNotEqualTo(originalHash);
    }
  }

  @TestTemplate
  void computeGloasBlockHashReadsBlockNumberAsUnsigned() {
    assertFieldIsHashedAsUnsigned(ExecutionPayloadBuilder::blockNumber);
  }

  @TestTemplate
  void computeGloasBlockHashReadsGasLimitAsUnsigned() {
    assertFieldIsHashedAsUnsigned(ExecutionPayloadBuilder::gasLimit);
  }

  @TestTemplate
  void computeGloasBlockHashReadsGasUsedAsUnsigned() {
    assertFieldIsHashedAsUnsigned(ExecutionPayloadBuilder::gasUsed);
  }

  @TestTemplate
  void computeGloasBlockHashReadsTimestampAsUnsigned() {
    assertFieldIsHashedAsUnsigned(ExecutionPayloadBuilder::timestamp);
  }

  @TestTemplate
  void computeGloasBlockHashReadsBlobGasUsedAsUnsigned() {
    assertFieldIsHashedAsUnsigned((builder, value) -> builder.blobGasUsed(() -> value));
  }

  @TestTemplate
  void computeGloasBlockHashReadsExcessBlobGasAsUnsigned() {
    assertFieldIsHashedAsUnsigned((builder, value) -> builder.excessBlobGas(() -> value));
  }

  @TestTemplate
  void computeGloasBlockHashReadsSlotNumberAsUnsigned() {
    assertFieldIsHashedAsUnsigned((builder, value) -> builder.slotNumber(() -> value));
  }

  private void assertFieldIsHashedAsUnsigned(
      final BiConsumer<ExecutionPayloadBuilder, UInt64> fieldSetter) {
    final ExecutionRequests executionRequests =
        schemaDefinitions.getExecutionRequestsSchema().createBuilder().build();
    for (final UInt64 value : UINT64_BOUNDARY_VALUES) {
      final ExecutionPayload payload =
          createExecutionPayload(
              Bytes32.ZERO, Bytes32.ZERO, builder -> fieldSetter.accept(builder, value));

      assertThat(
              ExecutionPayloadBlockHashCalculator.computeGloasBlockHash(
                  createEnvelope(payload, executionRequests),
                  spec.getExecutionRequestsDataCodec(SLOT)))
          .describedAs("field value %s", value)
          .isEqualTo(computeBesuHeaderHash(payload));
    }
  }

  /**
   * The hash of the Besu header of a payload with no transactions, withdrawals or execution
   * requests. Besu keeps the uint64 fields as the bits of a long and writes them as unsigned
   * scalars. The header is built with its constructor because the builder accepts no long below
   * zero for the block number, gas limit and gas used.
   */
  private static Bytes32 computeBesuHeaderHash(final ExecutionPayload executionPayload) {
    final ExecutionPayloadGloas payload = ExecutionPayloadGloas.required(executionPayload);
    final BlockHeader blockHeader =
        new BlockHeader(
            Hash.wrap(payload.getParentHash()),
            Hash.EMPTY_LIST_HASH,
            Address.wrap(payload.getFeeRecipient().getWrappedBytes()),
            Hash.wrap(payload.getStateRoot()),
            Hash.EMPTY_TRIE_HASH,
            Hash.wrap(payload.getReceiptsRoot()),
            new LogsBloomFilter(payload.getLogsBloom()),
            Difficulty.ZERO,
            payload.getBlockNumber().longValue(),
            payload.getGasLimit().longValue(),
            payload.getGasUsed().longValue(),
            payload.getTimestamp().longValue(),
            payload.getExtraData(),
            Wei.of(payload.getBaseFeePerGas().toBigInteger()),
            payload.getPrevRandao(),
            0L,
            Hash.EMPTY_TRIE_HASH,
            payload.getBlobGasUsed().longValue(),
            BlobGas.of(payload.getExcessBlobGas().bigIntegerValue()),
            PARENT_BEACON_BLOCK_ROOT,
            BodyValidation.requestsHash(List.of()),
            BodyValidation.balHash(payload.getBlockAccessList().getBytes()),
            payload.getSlotNumber().longValue(),
            new MainnetBlockHeaderFunctions());
    return Bytes32.wrap(blockHeader.getHash().getBytes());
  }

  private ExecutionPayloadEnvelope createEnvelope(
      final ExecutionPayload payload, final ExecutionRequests executionRequests) {
    return schemaDefinitions
        .getExecutionPayloadEnvelopeSchema()
        .create(payload, executionRequests, UInt64.ZERO, Bytes32.ZERO, PARENT_BEACON_BLOCK_ROOT);
  }

  private ExecutionPayload createExecutionPayload(
      final Bytes32 stateRoot, final Bytes32 blockHash) {
    return createExecutionPayload(stateRoot, blockHash, builder -> {});
  }

  private ExecutionPayload createExecutionPayload(
      final Bytes32 stateRoot,
      final Bytes32 blockHash,
      final Consumer<ExecutionPayloadBuilder> modifier) {
    return schemaDefinitions
        .getExecutionPayloadSchema()
        .createExecutionPayload(
            builder -> {
              modifier.accept(
                  builder
                      .parentHash(Bytes32.ZERO)
                      .feeRecipient(Bytes20.ZERO)
                      .stateRoot(stateRoot)
                      .receiptsRoot(Bytes32.ZERO)
                      .logsBloom(Bytes.wrap(new byte[256]))
                      .prevRandao(Bytes32.ZERO)
                      .blockNumber(SLOT)
                      .gasLimit(GAS_LIMIT)
                      .gasUsed(UInt64.ZERO)
                      .timestamp(TIMESTAMP)
                      .extraData(Bytes.EMPTY)
                      .baseFeePerGas(UInt256.ONE)
                      .blockHash(blockHash)
                      .transactions(List.of())
                      .withdrawals(List::of)
                      .blobGasUsed(() -> UInt64.ZERO)
                      .excessBlobGas(() -> UInt64.ZERO)
                      .blockAccessList(() -> EMPTY_BLOCK_ACCESS_LIST)
                      .slotNumber(() -> SLOT));
            });
  }

  private static Bytes createEmptyBlockAccessList() {
    final BytesValueRLPOutput rlpOutput = new BytesValueRLPOutput();
    rlpOutput.startList();
    rlpOutput.endList();
    return rlpOutput.encoded();
  }
}
