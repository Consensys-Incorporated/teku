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

package tech.pegasys.teku.spec.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.xmss.XmssConstants;

class DataStructureUtilPqTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  @Test
  void buildsPqStatesWithEveryValidatorInTheCore() {
    final BeaconState state = dataStructureUtil.randomBeaconState(16);

    assertThat(state).isInstanceOf(BeaconStatePq.class);
    assertThat(state.getValidators()).hasSize(16).allMatch(ValidatorPq.class::isInstance);
    final BeaconStatePq statePq = BeaconStatePq.required(state);
    assertThat(statePq.getBuilders()).isNotEmpty().allMatch(BuilderPq.class::isInstance);
    final UInt64 epoch = spec.computeEpochAtSlot(state.getSlot());
    final AttestingSet current =
        statePq.getAttestingSets().get(epoch.mod(statePq.getAttestingSets().size()).intValue());
    assertThat(current.getEpoch()).isEqualTo(epoch);
    assertThat(current.getCore()).hasSize(16);
    assertThat(current.getOrbit()).isEmpty();
    assertThat(state.getSchema().sszDeserialize(state.sszSerialize())).isEqualTo(state);
  }

  @Test
  void buildsPqValidatorsAndBuilders() {
    assertThat(dataStructureUtil.randomValidator()).isInstanceOf(ValidatorPq.class);
    assertThat(dataStructureUtil.randomBuilder()).isInstanceOf(BuilderPq.class);
    assertThatThrownBy(
            () ->
                dataStructureUtil.validatorBuilder().publicKey(dataStructureUtil.randomPublicKey()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void buildsXmssSignedPqBlocks() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(5);

    assertThat(block.getMessage().getBody()).isInstanceOf(BeaconBlockBodyPq.class);
    assertThat(block.getXmssSignature().toBytes().size()).isEqualTo(XmssConstants.SIGNATURE_SIZE);
    assertThat(
            spec.atSlot(block.getSlot())
                .getSchemaDefinitions()
                .getSignedBeaconBlockSchema()
                .sszDeserialize(block.sszSerialize()))
        .isEqualTo(block);
  }

  @Test
  void fillsFullPqBodies() {
    final BeaconBlockBody body = dataStructureUtil.randomFullBeaconBlockBody(UInt64.valueOf(5));

    final BeaconBlockBodyPq bodyPq = BeaconBlockBodyPq.required(body);
    assertThat(bodyPq.getAttestations().size())
        .isEqualTo(bodyPq.getSchema().getAttestationsSchema().getMaxLength());
    assertThat(bodyPq.getVrfRandaoReveal()).isNotEmpty();
  }

  @Test
  void signsPqAttestationsOncePerAttester() {
    final Attestation attestation = dataStructureUtil.randomAttestation();
    final AttestationPq attestationPq = (AttestationPq) attestation;
    assertThat(attestationPq.getXmssSignatures())
        .hasSize(attestationPq.getAggregationBits().getBitCount());

    final IndexedAttestation indexed = dataStructureUtil.randomIndexedAttestation();
    assertThat(indexed.getXmssSignatures()).hasSize(indexed.getAttestingIndices().size());

    final ProposerSlashing slashing = dataStructureUtil.randomProposerSlashing();
    assertThat(slashing.getHeader1().isXmssSigned()).isTrue();
    assertThat(slashing.getHeader2().isXmssSigned()).isTrue();
    assertThat(dataStructureUtil.randomAttesterSlashing().getAttestation1().getXmssSignatures())
        .hasSize(3);
  }

  @Test
  void signsPqEpbsMessagesWithXmss() {
    assertThat(dataStructureUtil.randomSignedExecutionPayloadBid().getXmssSignature()).isNotNull();
    assertThat(dataStructureUtil.randomSignedExecutionPayloadEnvelope(1).getXmssSignature())
        .isNotNull();
    assertThat(dataStructureUtil.randomSignedProposerPreferences().getXmssSignature()).isNotNull();
    assertThat(dataStructureUtil.randomSingleAttestation().getXmssSignature()).isNotNull();
  }
}
