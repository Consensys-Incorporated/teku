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

package tech.pegasys.teku.spec.logic.versions.gloas.block;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsBuilder;
import tech.pegasys.teku.spec.datastructures.execution.versions.pq.VoluntaryExitRequest;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.MutableBeaconStateGloas;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.BlockProcessingException;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsEip8483;
import tech.pegasys.teku.spec.util.DataStructureUtil;

/**
 * The bid of a FULL parent commits to the execution requests type of the parent's fork, so the
 * first blocks of EIP-8483 and PQ hash their parent's requests as the earlier fork's type.
 */
class ParentExecutionRequestsRootTest {

  private static final UInt64 EIP8483_FORK_EPOCH = UInt64.ONE;
  private static final UInt64 PQ_FORK_EPOCH = UInt64.valueOf(2);

  @Test
  void eip8483_parentBeforeTheForkIsHashedAsGloasRequests() throws Exception {
    final Spec spec = TestSpecFactory.createMinimalWithEip8483ForkEpoch(EIP8483_FORK_EPOCH);
    final ExecutionRequests requests = requestsBuilder(spec, SpecMilestone.EIP8483).build();

    final Bytes32 root = computeRoot(spec, EIP8483_FORK_EPOCH, UInt64.ZERO, requests);

    assertThat(root).isEqualTo(gloasRoot(spec, requests));
    assertThat(root).isNotEqualTo(requests.hashTreeRoot());
  }

  @Test
  void eip8483_parentBeforeTheForkCannotCarryPqRegistrations() {
    final Spec spec = TestSpecFactory.createMinimalWithEip8483ForkEpoch(EIP8483_FORK_EPOCH);
    final ExecutionRequests requests = withPqRegistration(spec, SpecMilestone.EIP8483);

    assertThatThrownBy(() -> computeRoot(spec, EIP8483_FORK_EPOCH, UInt64.ZERO, requests))
        .isInstanceOf(BlockProcessingException.class);
  }

  @Test
  void eip8483_parentAtTheForkIsHashedAsItsOwnType() throws Exception {
    final Spec spec = TestSpecFactory.createMinimalWithEip8483ForkEpoch(EIP8483_FORK_EPOCH);
    final ExecutionRequests requests = withPqRegistration(spec, SpecMilestone.EIP8483);

    assertThat(computeRoot(spec, EIP8483_FORK_EPOCH, EIP8483_FORK_EPOCH, requests))
        .isEqualTo(requests.hashTreeRoot());
  }

  @Test
  void eip8483_parentAtTheForkWithoutPqRegistrationsIsNotHashedAsGloasRequests() throws Exception {
    // Either root used to be accepted; only the one of the parent's fork is now
    final Spec spec = TestSpecFactory.createMinimalWithEip8483ForkEpoch(EIP8483_FORK_EPOCH);
    final ExecutionRequests requests = requestsBuilder(spec, SpecMilestone.EIP8483).build();

    assertThat(computeRoot(spec, EIP8483_FORK_EPOCH, EIP8483_FORK_EPOCH, requests))
        .isNotEqualTo(gloasRoot(spec, requests));
  }

  @Test
  void pq_parentBeforeEip8483IsHashedAsGloasRequests() throws Exception {
    final Spec spec = pqSpec();
    final ExecutionRequests requests = requestsBuilder(spec, SpecMilestone.PQ).build();

    assertThat(computeRoot(spec, PQ_FORK_EPOCH, UInt64.ZERO, requests))
        .isEqualTo(gloasRoot(spec, requests));
  }

  @Test
  void pq_parentAtEip8483IsHashedAsEip8483Requests() throws Exception {
    final Spec spec = pqSpec();
    final ExecutionRequests requests = requestsBuilder(spec, SpecMilestone.PQ).build();

    assertThat(computeRoot(spec, PQ_FORK_EPOCH, EIP8483_FORK_EPOCH, requests))
        .isEqualTo(
            SchemaDefinitionsEip8483.required(
                    spec.forMilestone(SpecMilestone.EIP8483).getSchemaDefinitions())
                .getExecutionRequestsSchema()
                .convertFrom(requests)
                .hashTreeRoot())
        .isNotEqualTo(gloasRoot(spec, requests))
        .isNotEqualTo(requests.hashTreeRoot());
  }

  @Test
  void pq_parentBeforeTheForkCannotCarryPqRequests() {
    final Spec spec = pqSpec();
    final ExecutionRequests requests = withVoluntaryExit(spec);

    assertThatThrownBy(() -> computeRoot(spec, PQ_FORK_EPOCH, EIP8483_FORK_EPOCH, requests))
        .isInstanceOf(BlockProcessingException.class);
  }

  @Test
  void pq_parentAtTheForkIsHashedAsItsOwnType() throws Exception {
    final Spec spec = pqSpec();
    final ExecutionRequests requests = withVoluntaryExit(spec);

    assertThat(computeRoot(spec, PQ_FORK_EPOCH, PQ_FORK_EPOCH, requests))
        .isEqualTo(requests.hashTreeRoot());
  }

  private static Spec pqSpec() {
    return TestSpecFactory.createMinimalPq(
        builder -> builder.eip8483ForkEpoch(EIP8483_FORK_EPOCH).pqForkEpoch(PQ_FORK_EPOCH));
  }

  private static Bytes32 computeRoot(
      final Spec spec,
      final UInt64 blockEpoch,
      final UInt64 parentEpoch,
      final ExecutionRequests requests)
      throws BlockProcessingException {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final UInt64 parentSlot = spec.computeStartSlotAtEpoch(parentEpoch);
    final BeaconStateGloas state =
        BeaconStateGloas.required(
            dataStructureUtil
                .stateBuilderGloas(8, 2, 0)
                .build()
                .updated(
                    s ->
                        MutableBeaconStateGloas.required(s)
                            .setLatestExecutionPayloadBid(
                                dataStructureUtil.randomExecutionPayloadBid(
                                    parentSlot, UInt64.ZERO))));
    final BlockProcessorGloas blockProcessor =
        (BlockProcessorGloas) spec.atEpoch(blockEpoch).getBlockProcessor();
    return blockProcessor.computeParentExecutionRequestsRoot(state, requests);
  }

  private static ExecutionRequestsBuilder requestsBuilder(
      final Spec spec, final SpecMilestone milestone) {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    return spec.forMilestone(milestone)
        .getSchemaDefinitions()
        .toVersionElectra()
        .orElseThrow()
        .getExecutionRequestsSchema()
        .createBuilder()
        .deposits(List.of(dataStructureUtil.randomDepositRequest()));
  }

  private static ExecutionRequests withPqRegistration(
      final Spec spec, final SpecMilestone milestone) {
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final SchemaDefinitionsEip8483 schemaDefinitions =
        SchemaDefinitionsEip8483.required(spec.forMilestone(milestone).getSchemaDefinitions());
    return requestsBuilder(spec, milestone)
        .validatorPqRegistrations(
            () ->
                List.of(
                    schemaDefinitions
                        .getValidatorPqRegistrationRequestSchema()
                        .create(
                            new Bytes20(Bytes.repeat((byte) 0x11, Bytes20.SIZE)),
                            dataStructureUtil.randomPublicKey(),
                            Bytes.repeat((byte) 0x22, 64))))
        .build();
  }

  private static ExecutionRequests withVoluntaryExit(final Spec spec) {
    return requestsBuilder(spec, SpecMilestone.PQ)
        .voluntaryExits(
            () -> List.of(new VoluntaryExitRequest(new DataStructureUtil(spec).randomBytes32())))
        .build();
  }

  private static Bytes32 gloasRoot(final Spec spec, final ExecutionRequests requests) {
    return spec.forMilestone(SpecMilestone.GLOAS)
        .getSchemaDefinitions()
        .toVersionElectra()
        .orElseThrow()
        .getExecutionRequestsSchema()
        .convertFrom(requests)
        .hashTreeRoot();
  }
}
