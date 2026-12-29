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
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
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
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig());
  private final PredicatesPq predicates = new PredicatesPq(config);

  // is_fully_withdrawable_validator and is_partially_withdrawable_validator: a non-zero execution
  // address, swept above the validator's own max_effective_balance
  @Test
  void withdrawabilityFollowsTheExecutionAddressAndMaxEffectiveBalance() {
    final UInt64 epoch = UInt64.valueOf(10);
    final Eth1Address address = Eth1Address.fromBytes(ADDRESS);
    final UInt64 maxEffectiveBalance = UInt64.valueOf(64 * ETH);
    final ValidatorPq exited =
        validator(address, maxEffectiveBalance, maxEffectiveBalance).withWithdrawableEpoch(epoch);
    assertThat(predicates.isFullyWithdrawableValidator(exited, UInt64.ONE, epoch)).isTrue();
    assertThat(
            predicates.isFullyWithdrawableValidator(
                validator(Eth1Address.ZERO, maxEffectiveBalance, maxEffectiveBalance)
                    .withWithdrawableEpoch(epoch),
                UInt64.ONE,
                epoch))
        .isFalse();

    final ValidatorPq atMax = validator(address, maxEffectiveBalance, maxEffectiveBalance);
    assertThat(predicates.isPartiallyWithdrawableValidator(atMax, UInt64.valueOf(65 * ETH)))
        .isTrue();
    assertThat(predicates.isPartiallyWithdrawableValidator(atMax, maxEffectiveBalance)).isFalse();
    assertThat(
            predicates.isPartiallyWithdrawableValidator(
                validator(address, maxEffectiveBalance, UInt64.valueOf(63 * ETH)),
                UInt64.valueOf(65 * ETH)))
        .isFalse();
    assertThat(
            predicates.isPartiallyWithdrawableValidator(
                validator(Eth1Address.ZERO, maxEffectiveBalance, maxEffectiveBalance),
                UInt64.valueOf(65 * ETH)))
        .isFalse();
    assertThat(spec.forMilestone(SpecMilestone.IZAR).miscHelpers().getMaxEffectiveBalance(atMax))
        .isEqualTo(maxEffectiveBalance);
  }

  @Test
  void legacyPubkeysAreThoseWithoutTheXmssPrefix() {
    final Bytes bls =
        Bytes.fromHexString(
            "0x97f1d3a73197d7942695638c4fa9ac0fc3688c4f9774b905a14e3a3f171bac586c55e83ff97a1aeffb3af00adb22c6bb");
    assertThat(PredicatesPq.isLegacyPubkey(bls)).isTrue();
    assertThat(PredicatesPq.isLegacyPubkey(Bytes.concatenate(Bytes.wrap(new byte[8]), key(1))))
        .isFalse();
    final Bytes almostPrefixed =
        Bytes.concatenate(Bytes.wrap(new byte[7]), Bytes.of(1), Bytes.wrap(new byte[40]));
    assertThat(PredicatesPq.isLegacyPubkey(almostPrefixed)).isTrue();
  }

  @Test
  void computeVrfLeafMatchesTheSpec() {
    final Bytes secret = Bytes.wrap(range(40));
    assertThat(PredicatesPq.computeVrfLeaf(secret, UInt64.valueOf(5)))
        .isEqualTo(
            Bytes.fromHexString(
                "0xd364370a4e16e6b70c855a3d8acc323088451b0ce04a451fd38143c98279adb2506fff965644d345"));
  }

  @Test
  void placeholderTreesHaveTheSpecRoots() {
    assertThat(PqTestVrfTrees.getRoot(0))
        .isEqualTo(
            Bytes.fromHexString(
                "0xfb907438becbba1d3e85940c8916641ed1ad8ffe46ff851330f512498601db0137e52961a14f5e7d"));
    assertThat(PqTestVrfTrees.getRoot(1))
        .isEqualTo(
            Bytes.fromHexString(
                "0xe146b7411c4fbef1d6978dac5e9a703ea60573660bbe2aae4397fd56604801e3309c5857e89a48d9"));
  }

  // The spec's test_vrf_proof, on a state of two validators at slot 9
  @Test
  void validVrfProof() {
    final BeaconStatePq state = stateWithPlaceholderVrfTrees();
    final UInt64 slot = UInt64.valueOf(9);
    final List<Bytes> proof = PqTestVrfTrees.getProof(0, slot);
    assertThat(predicates.isValidVrfProof(state, 0, slot, proof)).isTrue();
    // eth-xmss-vrf agrees
    assertThat(Vrf.verify(PqTestVrfTrees.getRoot(0), slot, proof)).isTrue();
  }

  @Test
  void vrfProofWithWrongSecret() {
    final BeaconStatePq state = stateWithPlaceholderVrfTrees();
    final UInt64 slot = UInt64.valueOf(9);
    final List<Bytes> proof = new ArrayList<>(PqTestVrfTrees.getProof(0, slot));
    proof.set(0, Bytes.repeat((byte) 0x01, 40));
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
  void vrfProofsAgreeWithEthXmssVrfAcrossSlots() {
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
            config,
            spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions().getSchemaRegistry());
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

  // bytes 1 and 2 ask for a sweep threshold in increments, here of 1 ETH
  static Bytes32 credentials(final byte prefix, final int thresholdEth) {
    return Bytes32.wrap(
        Bytes.concatenate(
            Bytes.of(prefix),
            Bytes.of(thresholdEth & 0xFF, (thresholdEth >> 8) & 0xFF),
            Bytes.wrap(new byte[9]),
            ADDRESS));
  }

  private static ValidatorPq validator(
      final Bytes32 credentials, final Bytes vrfRoot, final int keySeed) {
    return new ValidatorPq(
        0,
        XmssPublicKey.fromBytes(key(keySeed)),
        vrfRoot,
        Eth1Address.fromBytes(credentials.slice(12)),
        UInt64.valueOf(32_000_000_000L),
        UInt64.valueOf(32 * ETH),
        false,
        UInt64.ZERO,
        UInt64.ZERO,
        UInt64.MAX_VALUE,
        UInt64.MAX_VALUE);
  }

  private static ValidatorPq validator(
      final Eth1Address executionAddress,
      final UInt64 maxEffectiveBalance,
      final UInt64 effectiveBalance) {
    return new ValidatorPq(
        0,
        XmssPublicKey.fromBytes(key(0)),
        Bytes.wrap(new byte[40]),
        executionAddress,
        maxEffectiveBalance,
        effectiveBalance,
        false,
        UInt64.ZERO,
        UInt64.ZERO,
        UInt64.MAX_VALUE,
        UInt64.MAX_VALUE);
  }

  private static Bytes key(final int seed) {
    return Bytes.repeat((byte) (seed + 1), 40);
  }

  private static byte[] range(final int size) {
    final byte[] bytes = new byte[size];
    for (int i = 0; i < size; i++) {
      bytes[i] = (byte) i;
    }
    return bytes;
  }
}
