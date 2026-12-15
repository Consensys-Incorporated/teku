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

package tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.statediff.TreeDiff;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffCodec;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateSchema;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.common.BeaconStateFields;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit.PendingDepositSchema;
import tech.pegasys.teku.spec.util.DataStructureUtil;

@TestSpecContext(allMilestones = true)
class BeaconStateDiffSupportTest {

  /**
   * The differ of a milestone checks, when it is built, that every delta and front shift field the
   * state of that milestone has is of the shape its declaration needs. A node builds it on the
   * first diff of the milestone, so a milestone that changes one of those fields has to fail here
   * instead.
   */
  @TestTemplate
  void declaredFieldsHaveTheShapeTheirDeclarationNeedsInEveryMilestone(
      final SpecContext specContext) {
    final BeaconStateDiffSupport support = new BeaconStateDiffSupport(specContext.getSpec());

    assertThatCode(() -> support.differFor(UInt64.ZERO)).doesNotThrowAnyException();
  }

  /**
   * A pending deposit made with the public key of a validator as it is read from the state, not
   * made anew from its bytes. The validators of a state loaded from disk are packed into
   * supernodes, and a public key read from one is a supernode of its own, which the pending
   * deposits then hold. The state transition makes its public keys from bytes, so this guards a
   * change of that.
   */
  @Test
  @SuppressWarnings("unchecked")
  void rebuildsAStateHoldingThePublicKeyReadFromAPackedValidator() {
    final Spec spec = TestSpecFactory.createMinimal(SpecMilestone.ELECTRA);
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final BeaconStateDiffSupport support = new BeaconStateDiffSupport(spec);
    final BeaconStateSchema<?, ?> schema = support.schemaFor(UInt64.ZERO);
    final BeaconState base =
        schema.sszDeserialize(dataStructureUtil.randomBeaconState(64).sszSerialize());
    final int field = schema.getFieldIndex(BeaconStateFields.PENDING_DEPOSITS);
    final SszListSchema<PendingDeposit, ?> depositsSchema =
        (SszListSchema<PendingDeposit, ?>) schema.getChildSchema(field);
    final PendingDeposit other = dataStructureUtil.randomPendingDeposit();
    final PendingDeposit deposit =
        ((PendingDepositSchema) depositsSchema.getElementSchema())
            .create(
                base.getValidators().get(0).getAny(0),
                other.getAny(1),
                other.getAny(2),
                other.getAny(3),
                other.getAny(4));
    assertThat(deposit.getBackingNode().get(deposit.getSchema().getChildGeneralizedIndex(0)))
        .isInstanceOf(SszSuperNode.class);
    final BeaconState target =
        base.updated(
            state -> state.set(field, depositsSchema.createFromElements(List.of(deposit))));

    final Map<Bytes32, Bytes> supernodes = new HashMap<>();
    final TreeDiff diff =
        TreeDiffCodec.deserialize(
            TestTreeDiffs.serialize(
                support
                    .differFor(UInt64.ZERO)
                    .diff(base.getBackingNode(), target.getBackingNode(), supernodes::put)));
    final TreeNode rebuilt =
        TestTreeDiffs.apply(
            support.applierFor(UInt64.ZERO),
            base.getBackingNode(),
            diff,
            TestTreeDiffs.source(supernodes));

    assertThat(supernodes).isEmpty();
    assertThat(rebuilt.hashTreeRoot()).isEqualTo(target.hashTreeRoot());
    assertThat(schema.createFromBackingNode(rebuilt).sszSerialize())
        .isEqualTo(target.sszSerialize());
  }
}
