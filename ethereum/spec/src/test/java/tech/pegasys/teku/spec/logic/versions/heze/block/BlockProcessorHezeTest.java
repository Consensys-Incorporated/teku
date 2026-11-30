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

package tech.pegasys.teku.spec.logic.versions.heze.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.cache.IndexedAttestationCache;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.common.BlockBodyFields;
import tech.pegasys.teku.spec.datastructures.execution.NewPayloadRequest;
import tech.pegasys.teku.spec.datastructures.execution.Transaction;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.InclusionList;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.generator.ChainBuilder.BlockOptions;
import tech.pegasys.teku.spec.logic.common.block.BlockProcessor;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.StateTransitionException;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class BlockProcessorHezeTest {
  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void createBlock_shouldNotRequireRemovedFields(final boolean skipStateTransition) {
    final ChainBuilder chainBuilder = ChainBuilder.create(spec);
    chainBuilder.generateGenesis();

    final SignedBlockAndState block =
        chainBuilder.generateBlockAtSlot(
            UInt64.ONE, BlockOptions.create().setSkipStateTransition(skipStateTransition));

    assertThat(block.getSlot()).isEqualTo(UInt64.ONE);
    assertThat(
            block
                .getBlock()
                .getMessage()
                .getBody()
                .getSchema()
                .getFieldIndex(BlockBodyFields.DEPOSITS))
        .isEqualTo(-1);
  }

  @Test
  void processAndValidateBlock_shouldNotReadRemovedDeposits() {
    final BeaconState state = dataStructureUtil.randomBeaconState();
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock();
    final BlockProcessor blockProcessor = spec.getGenesisSpec().getBlockProcessor();

    assertThatThrownBy(
            () ->
                blockProcessor.processAndValidateBlock(
                    block,
                    state,
                    IndexedAttestationCache.NOOP,
                    BLSSignatureVerifier.NOOP,
                    Optional.empty(),
                    Optional.empty()))
        .isInstanceOf(StateTransitionException.class)
        .hasCauseInstanceOf(BlockProcessingException.class);
  }

  @Test
  void computeNewPayloadRequest_shouldPreserveCommitteePositionsAndDuplicateTransactions()
      throws Exception {
    final var schemas = SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions());
    final var schema = schemas.getInclusionListSchema();
    final var transactionSchema = schema.getTransactionSchema();
    final BeaconState state = ChainBuilder.create(spec).generateGenesis().getState();
    final var committee =
        spec.getGenesisSpec()
            .getInclusionListUtil()
            .orElseThrow()
            .getInclusionListCommittee(state, state.getSlot().minusMinZero(1));
    final InclusionList first =
        schema.create(
            UInt64.ZERO,
            UInt64.valueOf(committee.getInt(0)),
            Bytes32.ZERO,
            List.of(
                transactionSchema.fromBytes(Bytes.of(1)),
                transactionSchema.fromBytes(Bytes.of(1))));
    final InclusionList second =
        schema.create(
            UInt64.ZERO,
            UInt64.valueOf(committee.getInt(1)),
            Bytes32.ZERO,
            List.of(
                transactionSchema.fromBytes(Bytes.of(1)),
                transactionSchema.fromBytes(Bytes.of(2))));
    final BeaconBlockBody body = mock(BeaconBlockBody.class);
    when(body.getOptionalExecutionPayload())
        .thenReturn(Optional.of(dataStructureUtil.randomExecutionPayload()));
    when(body.getOptionalBlobKzgCommitments())
        .thenReturn(Optional.of(schemas.getBlobKzgCommitmentsSchema().getDefault()));
    when(body.getOptionalExecutionRequests())
        .thenReturn(Optional.of(dataStructureUtil.randomExecutionRequests()));

    final NewPayloadRequest request =
        spec.getGenesisSpec()
            .getBlockProcessor()
            .computeNewPayloadRequest(state, body, Optional.of(List.of(first, second)));

    assertThat(request.getInclusionLists())
        .hasValueSatisfying(
            lists -> {
              assertThat(lists).hasSize(committee.size());
              for (int position = 0; position < committee.size(); position++) {
                final var expected =
                    committee.getInt(position) == committee.getInt(0)
                        ? first.getTransactions().asList()
                        : committee.getInt(position) == committee.getInt(1)
                            ? second.getTransactions().asList()
                            : List.<Transaction>of();
                assertThat(lists.get(position)).containsExactlyElementsOf(expected);
              }
            });
    assertThat(request.getOmissionClaims())
        .contains(schemas.getOmissionClaimsSchema().getDefault());
  }
}
