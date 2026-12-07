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

package tech.pegasys.teku.spec.logic.versions.pq.operations.validation;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.common.io.Resources;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.IndexedAttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.common.operations.validation.OperationInvalidReason;
import tech.pegasys.teku.spec.logic.versions.phase0.operations.validation.AttesterSlashingValidator.AttesterSlashingInvalidReason;
import tech.pegasys.teku.spec.logic.versions.pq.crypto.StarkProofVerifier;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class AttesterSlashingValidatorPqTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SpecVersion specVersion = spec.forMilestone(SpecMilestone.PQ);
  private final SpecConfigPq config = SpecConfigPq.required(specVersion.getConfig());
  private final SchemaDefinitionsPq schemaDefinitions =
      SchemaDefinitionsPq.required(specVersion.getSchemaDefinitions());
  private final PredicatesPq predicates = new PredicatesPq(config);
  private final MiscHelpersPq miscHelpers =
      new MiscHelpersPq(config, predicates, schemaDefinitions);
  private final BeaconStateAccessorsPq accessors =
      new BeaconStateAccessorsPq(config, schemaDefinitions, predicates, miscHelpers);

  private final List<Bytes> verifiedProofs = new ArrayList<>();
  private boolean starkResult = true;
  private final StarkProofVerifier starkVerifier =
      (statements, proof) -> {
        verifiedProofs.add(proof);
        return starkResult;
      };
  private final AttesterSlashingValidatorPq validator =
      new AttesterSlashingValidatorPq(
          predicates,
          accessors,
          new AttestationUtilPq(
              config,
              schemaDefinitions,
              accessors,
              miscHelpers,
              starkVerifier,
              (publicKey, leafIndex, message, signature) -> false));

  private final IndexedAttestationPqSchema indexedSchema =
      schemaDefinitions.getPqAttestationSchemas().getIndexedAttestationSchema();
  // A double vote: one target epoch, two block roots
  private final AttestationData data1 = data();
  private final AttestationData data2 = data();
  private final Bytes proof1 = Bytes.fromHexString("0x01");
  private final Bytes proof2 = Bytes.fromHexString("0x02");

  @Test
  void validSlashing_verifiesBothProofsAndCapturesTheSlashedIndex() throws Exception {
    final BeaconState state = fixtureGenesis();
    final List<UInt64> captured = new ArrayList<>();

    assertThat(
            validator.validate(
                state.getFork(),
                state,
                slashing(indexed(data1, proof1, 3, 7), indexed(data2, proof2, 7, 12)),
                captured::add))
        .isEmpty();
    assertThat(verifiedProofs).containsExactly(proof1, proof2);
    assertThat(captured).containsExactly(UInt64.valueOf(7));
  }

  @Test
  void slashingOfNoSlashableValidator_isRejectedWithoutVerifyingAProof() throws Exception {
    final BeaconState genesis = fixtureGenesis();
    final BeaconState state =
        genesis.updated(
            mutable ->
                mutable
                    .getValidators()
                    .set(7, ((ValidatorPq) genesis.getValidators().get(7)).withSlashed(true)));

    assertThat(validate(state, indexed(data1, proof1, 7), indexed(data2, proof2, 7)))
        .contains(AttesterSlashingInvalidReason.NO_ONE_SLASHED);
    assertThat(validate(state, indexed(data1, proof1, 3), indexed(data2, proof2, 12)))
        .contains(AttesterSlashingInvalidReason.NO_ONE_SLASHED);
    assertThat(verifiedProofs).isEmpty();
  }

  @Test
  void invalidIndicesInEitherAttestation_areRejectedWithoutVerifyingAProof() throws Exception {
    final BeaconState state = fixtureGenesis();
    final int unknown = state.getValidators().size();

    assertThat(validate(state, indexed(data1, proof1, 7, 3), indexed(data2, proof2, 7)))
        .contains(AttesterSlashingInvalidReason.ATTESTATION_1_INVALID);
    assertThat(validate(state, indexed(data1, proof1, 7), indexed(data2, proof2, 7, 7)))
        .contains(AttesterSlashingInvalidReason.ATTESTATION_2_INVALID);
    assertThat(validate(state, indexed(data1, proof1, 7, unknown), indexed(data2, proof2, 7)))
        .contains(AttesterSlashingInvalidReason.ATTESTATION_1_INVALID);
    assertThat(validate(state, indexed(data1, proof1, 7), indexed(data2, proof2)))
        .contains(AttesterSlashingInvalidReason.ATTESTATION_2_INVALID);
    assertThat(verifiedProofs).isEmpty();
  }

  @Test
  void invalidProof_isRejectedAndCapturesNothing() throws Exception {
    final BeaconState state = fixtureGenesis();
    final List<UInt64> captured = new ArrayList<>();
    starkResult = false;

    assertThat(
            validator.validate(
                state.getFork(),
                state,
                slashing(indexed(data1, proof1, 7), indexed(data2, proof2, 7)),
                captured::add))
        .contains(AttesterSlashingInvalidReason.ATTESTATION_1_INVALID);
    assertThat(verifiedProofs).containsExactly(proof1);
    assertThat(captured).isEmpty();
  }

  private Optional<OperationInvalidReason> validate(
      final BeaconState state,
      final IndexedAttestation attestation1,
      final IndexedAttestation attestation2) {
    return validator.validate(state.getFork(), state, slashing(attestation1, attestation2));
  }

  private AttesterSlashing slashing(
      final IndexedAttestation attestation1, final IndexedAttestation attestation2) {
    return schemaDefinitions.getAttesterSlashingSchema().create(attestation1, attestation2);
  }

  private IndexedAttestation indexed(
      final AttestationData data, final Bytes proof, final long... indices) {
    final List<UInt64> attesters = new ArrayList<>();
    for (final long index : indices) {
      attesters.add(UInt64.valueOf(index));
    }
    return indexedSchema.create(
        indexedSchema.getAttestingIndicesSchema().of(attesters), data, proof);
  }

  private AttestationData data() {
    return new AttestationData(
        UInt64.valueOf(9),
        UInt64.ZERO,
        dataStructureUtil.randomBytes32(),
        new Checkpoint(UInt64.ZERO, dataStructureUtil.randomBytes32()),
        new Checkpoint(UInt64.ONE, dataStructureUtil.randomBytes32()));
  }

  private BeaconState fixtureGenesis() throws Exception {
    return schemaDefinitions
        .getPqBeaconStateSchema()
        .sszDeserialize(
            Bytes.wrap(
                Resources.toByteArray(
                    Resources.getResource(
                        "tech/pegasys/teku/spec/datastructures/state/beaconstate/versions/pq/"
                            + "pq_genesis_minimal.ssz"))));
  }
}
