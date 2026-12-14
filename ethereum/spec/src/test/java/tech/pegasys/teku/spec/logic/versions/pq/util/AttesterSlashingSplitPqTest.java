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

package tech.pegasys.teku.spec.logic.versions.pq.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.List;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationLight;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationSchema;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.pq.PqTestGenesis;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/**
 * Each attesting index of a PQ attester slashing carries its own signature, so any subset of the
 * shared indices is itself a valid attester slashing (validator.md, Attester slashings).
 */
class AttesterSlashingSplitPqTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final BeaconState state = PqTestGenesis.createGenesisState(spec, 16);
  private final AttestationUtilPq attestationUtil =
      AttestationUtilPq.required(spec.getGenesisSpec().getAttestationUtil());

  @Test
  void splitsTheSharedIndicesIntoValidSlashingsThatKeepEachSignature() {
    // A double vote: attesters 1 to 4 for one head, 2 to 5 for another, in the same epoch
    final AttesterSlashing slashing = attesterSlashing(List.of(1, 2, 3, 4), List.of(2, 3, 4, 5));
    assertThat(slashing.getIntersectingValidatorIndices())
        .containsExactlyInAnyOrder(UInt64.valueOf(2), UInt64.valueOf(3), UInt64.valueOf(4));

    final List<AttesterSlashing> parts =
        attestationUtil.splitAttesterSlashing(slashing, indices(4, 2, 3), 2);

    assertThat(parts).hasSize(2);
    assertThat(parts.get(0).getAttestation1().getAttestingIndices().asListUnboxed())
        .containsExactly(UInt64.valueOf(2), UInt64.valueOf(3));
    assertThat(parts.get(0).getAttestation2().getAttestingIndices().asListUnboxed())
        .containsExactly(UInt64.valueOf(2), UInt64.valueOf(3));
    assertThat(parts.get(1).getAttestation1().getAttestingIndices().asListUnboxed())
        .containsExactly(UInt64.valueOf(4));
    for (final AttesterSlashing part : parts) {
      assertKeepsSignatures(part.getAttestation1(), slashing.getAttestation1());
      assertKeepsSignatures(part.getAttestation2(), slashing.getAttestation2());
      assertThat(part.getAttestation1().getData()).isEqualTo(slashing.getAttestation1().getData());
      assertThat(spec.validateAttesterSlashing(state, part)).isEmpty();
      assertThat(isValid(part.getAttestation1())).isTrue();
      assertThat(isValid(part.getAttestation2())).isTrue();
    }
  }

  @Test
  void refusesAnIndexThatBothAttestationsDoNotShare() {
    final AttesterSlashing slashing = attesterSlashing(List.of(1, 2), List.of(2, 3));

    assertThatThrownBy(() -> attestationUtil.splitAttesterSlashing(slashing, indices(1, 2), 2))
        .isInstanceOf(IllegalArgumentException.class);
  }

  private void assertKeepsSignatures(
      final IndexedAttestation part, final IndexedAttestation original) {
    final List<UInt64> originalIndices = original.getAttestingIndices().asListUnboxed();
    final List<UInt64> partIndices = part.getAttestingIndices().asListUnboxed();
    for (int i = 0; i < partIndices.size(); i++) {
      assertThat(part.getXmssSignatures().get(i))
          .isEqualTo(original.getXmssSignatures().get(originalIndices.indexOf(partIndices.get(i))));
    }
  }

  private boolean isValid(final IndexedAttestation indexedAttestation) {
    return attestationUtil
        .isValidIndexedAttestation(
            state.getFork(),
            state,
            IndexedAttestationLight.fromSsz(indexedAttestation),
            XmssSignatureVerifier.LEAN_XMSS)
        .isSuccessful();
  }

  private AttesterSlashing attesterSlashing(
      final List<Integer> attesters1, final List<Integer> attesters2) {
    final Checkpoint target = new Checkpoint(UInt64.ZERO, Bytes32.ZERO);
    final AttestationData data1 =
        new AttestationData(UInt64.ONE, UInt64.ZERO, Bytes32.repeat((byte) 0x01), target, target);
    final AttestationData data2 =
        new AttestationData(UInt64.ONE, UInt64.ZERO, Bytes32.repeat((byte) 0x02), target, target);
    return spec.getGenesisSchemaDefinitions()
        .getAttesterSlashingSchema()
        .create(indexedAttestation(data1, attesters1), indexedAttestation(data2, attesters2));
  }

  private IndexedAttestation indexedAttestation(
      final AttestationData data, final List<Integer> attesters) {
    final SigningRootUtil signingRootUtil = new SigningRootUtil(spec);
    final List<XmssSignature> signatures =
        attesters.stream()
            .map(
                attester ->
                    PqTestKeys.sign(
                        attester,
                        signingRootUtil.signingRootForSignAttestationData(
                            data, state.getForkInfo())))
            .toList();
    final IndexedAttestationSchema schema =
        spec.getGenesisSchemaDefinitions().getIndexedAttestationSchema();
    return schema.create(
        schema.getAttestingIndicesSchema().of(attesters.stream().map(UInt64::valueOf).toList()),
        data,
        signatures);
  }

  private static List<UInt64> indices(final int... indices) {
    return Arrays.stream(indices).mapToObj(UInt64::valueOf).toList();
  }
}
