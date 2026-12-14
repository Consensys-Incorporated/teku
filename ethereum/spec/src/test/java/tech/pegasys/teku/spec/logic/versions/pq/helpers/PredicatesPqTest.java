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

package tech.pegasys.teku.spec.logic.versions.pq.helpers;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.util.pq.PqTestVrfTrees;
import tech.pegasys.teku.xmss.Vrf;
import tech.pegasys.teku.xmss.XmssPublicKey;

class PredicatesPqTest {
  private static final long ETH = 1_000_000_000L;
  private static final Bytes ADDRESS = Bytes.repeat((byte) 0x22, 20);

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final SpecConfigPq config =
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.PQ).getConfig());
  private final PredicatesPq predicates = new PredicatesPq(config);

  @Test
  void bytesToUInt16IsLittleEndian() {
    assertThat(PredicatesPq.bytesToUInt16(Bytes.fromHexString("0x0020"))).isEqualTo(8192);
    assertThat(PredicatesPq.bytesToUInt16(Bytes.fromHexString("0xffff"))).isEqualTo(65535);
  }

  // The spec's test_max_effective_balance_from_credentials
  @ParameterizedTest
  @CsvSource({
    "0, 2048",
    "32, 2048",
    "2047, 2048",
    "2048, 2048",
    "4096, 4096",
    "8192, 8192",
    "31, 2048",
    "8193, 2048"
  })
  void maxEffectiveBalanceComesFromCompoundingCredentials(
      final int capEth, final long expectedEth) {
    final ValidatorPq validator = validator(credentials((byte) 0x02, capEth), Bytes.EMPTY);
    assertThat(predicates.getMaxEffectiveBalance(validator))
        .isEqualTo(UInt64.valueOf(expectedEth * ETH));
  }

  @Test
  void maxEffectiveBalanceOfExecutionCredentialsIsTheActivationBalance() {
    final ValidatorPq validator = validator(credentials((byte) 0x01, 8192), Bytes.EMPTY);
    assertThat(predicates.getMaxEffectiveBalance(validator))
        .isEqualTo(config.getMinActivationBalance());
  }

  @Test
  void partialWithdrawalsUseTheCredentialsMaximum() {
    final ValidatorPq atCap =
        validator(credentials((byte) 0x02, 4096), Bytes.EMPTY)
            .withEffectiveBalance(UInt64.valueOf(4096 * ETH));
    assertThat(predicates.isPartiallyWithdrawableValidator(atCap, UInt64.valueOf(4097 * ETH)))
        .isTrue();
    assertThat(predicates.isPartiallyWithdrawableValidator(atCap, UInt64.valueOf(4096 * ETH)))
        .isFalse();
    // Under Electra's rule a 2,048 ETH validator with these credentials would be withdrawable
    final ValidatorPq belowCap = atCap.withEffectiveBalance(UInt64.valueOf(2048 * ETH));
    assertThat(predicates.isPartiallyWithdrawableValidator(belowCap, UInt64.valueOf(3000 * ETH)))
        .isFalse();
  }

  @Test
  void legacyPubkeysAreThoseWithoutTheXmssPrefix() {
    final Bytes bls =
        Bytes.fromHexString(
            "0x97f1d3a73197d7942695638c4fa9ac0fc3688c4f9774b905a14e3a3f171bac586c55e83ff97a1aeffb3af00adb22c6bb");
    assertThat(PredicatesPq.isLegacyPubkey(bls)).isTrue();
    assertThat(PredicatesPq.isLegacyPubkey(Bytes.concatenate(Bytes.wrap(new byte[12]), key(1))))
        .isFalse();
    final Bytes almostPrefixed =
        Bytes.concatenate(Bytes.wrap(new byte[11]), Bytes.of(1), Bytes.wrap(new byte[36]));
    assertThat(PredicatesPq.isLegacyPubkey(almostPrefixed)).isTrue();
  }

  @Test
  void computeVrfLeafMatchesTheSpec() {
    final Bytes secret = Bytes.wrap(range(36));
    assertThat(PredicatesPq.computeVrfLeaf(secret, UInt64.valueOf(5)))
        .isEqualTo(
            Bytes.fromHexString(
                "0x1048b40fdfeca1139a977f8157fb5609e91ba6bcdcb04cfd7f1826887eaecb32adad341a"));
  }

  @Test
  void placeholderTreesHaveTheSpecRoots() {
    assertThat(PqTestVrfTrees.getRoot(0))
        .isEqualTo(
            Bytes.fromHexString(
                "0x778a157ca5c534f1efd5d0d0b2fe532df67e2f4de3adc7492ae7bce89b3cf3db35c7fb11"));
    assertThat(PqTestVrfTrees.getRoot(1))
        .isEqualTo(
            Bytes.fromHexString(
                "0x88e2bc48cbc410252869dc3da9045084280cbe9938d099a0a639f8e9828a6e14abaa9ef3"));
  }

  // The spec's test_vrf_proof, on a state of two validators at slot 9
  @Test
  void validVrfProof() {
    final BeaconStatePq state = stateWithPlaceholderVrfTrees();
    final UInt64 slot = UInt64.valueOf(9);
    final List<Bytes> proof = PqTestVrfTrees.getProof(0, slot);
    assertThat(predicates.isValidVrfProof(state, 0, slot, proof)).isTrue();
    // lean-pq agrees
    assertThat(Vrf.verify(PqTestVrfTrees.getRoot(0), slot, proof)).isTrue();
  }

  @Test
  void vrfProofWithWrongSecret() {
    final BeaconStatePq state = stateWithPlaceholderVrfTrees();
    final UInt64 slot = UInt64.valueOf(9);
    final List<Bytes> proof = new ArrayList<>(PqTestVrfTrees.getProof(0, slot));
    proof.set(0, Bytes.repeat((byte) 0x01, 36));
    assertThat(predicates.isValidVrfProof(state, 0, slot, proof)).isFalse();
    assertThat(Vrf.verify(PqTestVrfTrees.getRoot(0), slot, proof)).isFalse();
  }

  @Test
  void vrfProofForWrongSlot() {
    final BeaconStatePq state = stateWithPlaceholderVrfTrees();
    final List<Bytes> proof = PqTestVrfTrees.getProof(0, UInt64.valueOf(9));
    assertThat(predicates.isValidVrfProof(state, 0, UInt64.valueOf(10), proof)).isFalse();
  }

  @Test
  void vrfProofOfOtherValidator() {
    final BeaconStatePq state = stateWithPlaceholderVrfTrees();
    final UInt64 slot = UInt64.valueOf(9);
    assertThat(predicates.isValidVrfProof(state, 0, slot, PqTestVrfTrees.getProof(1, slot)))
        .isFalse();
    assertThat(predicates.isValidVrfProof(state, 1, slot, PqTestVrfTrees.getProof(1, slot)))
        .isTrue();
  }

  @Test
  void vrfProofsAgreeWithLeanPqAcrossSlots() {
    final Bytes root = PqTestVrfTrees.getRoot(3);
    for (final long slot : new long[] {0, 1, 2, 255, 4096, 65535}) {
      final List<Bytes> proof = PqTestVrfTrees.getProof(3, UInt64.valueOf(slot));
      assertThat(PredicatesPq.isValidVrfProof(root, UInt64.valueOf(slot), proof)).isTrue();
      assertThat(Vrf.verify(root, UInt64.valueOf(slot), proof)).isTrue();
      assertThat(PredicatesPq.isValidVrfProof(root, UInt64.valueOf(slot + 1), proof)).isFalse();
    }
  }

  @Test
  void toVersionPqIsSelf() {
    assertThat(PredicatesPq.required(predicates)).isSameAs(predicates);
    assertThat(spec.forMilestone(SpecMilestone.HEZE).predicates().toVersionPq()).isEmpty();
  }

  private BeaconStatePq stateWithPlaceholderVrfTrees() {
    final BeaconStateSchemaPq schema =
        BeaconStateSchemaPq.create(
            config, spec.forMilestone(SpecMilestone.PQ).getSchemaDefinitions().getSchemaRegistry());
    return schema
        .createEmpty()
        .updatedPq(
            state -> {
              state.setSlot(UInt64.valueOf(9));
              for (int index = 0; index < 2; index++) {
                state
                    .getValidators()
                    .append(
                        validator(
                            credentials((byte) 0x02, 0), PqTestVrfTrees.getRoot(index), index));
              }
            });
  }

  static Bytes32 credentials(final byte prefix, final int capEth) {
    return Bytes32.wrap(
        Bytes.concatenate(
            Bytes.of(prefix),
            Bytes.of(capEth & 0xFF, (capEth >> 8) & 0xFF),
            Bytes.wrap(new byte[9]),
            ADDRESS));
  }

  private static ValidatorPq validator(final Bytes32 credentials, final Bytes vrfRoot) {
    return validator(credentials, vrfRoot.isEmpty() ? Bytes.wrap(new byte[36]) : vrfRoot, 0);
  }

  private static ValidatorPq validator(
      final Bytes32 credentials, final Bytes vrfRoot, final int keySeed) {
    return new ValidatorPq(
        XmssPublicKey.fromBytes(key(keySeed)),
        vrfRoot,
        credentials,
        UInt64.valueOf(32 * ETH),
        false,
        UInt64.ZERO,
        UInt64.ZERO,
        UInt64.MAX_VALUE,
        UInt64.MAX_VALUE);
  }

  private static Bytes key(final int seed) {
    return Bytes.repeat((byte) (seed + 1), 36);
  }

  private static byte[] range(final int size) {
    final byte[] bytes = new byte[size];
    for (int i = 0; i < size; i++) {
      bytes[i] = (byte) i;
    }
    return bytes;
  }
}
