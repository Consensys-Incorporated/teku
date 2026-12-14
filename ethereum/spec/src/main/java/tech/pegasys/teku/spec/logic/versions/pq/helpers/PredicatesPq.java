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

import static tech.pegasys.teku.spec.constants.PqConstants.VRF_LEAF_DOMAIN;
import static tech.pegasys.teku.spec.constants.PqConstants.VRF_NODE_SIZE;
import static tech.pegasys.teku.spec.constants.PqConstants.VRF_TREE_DEPTH;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;
import static tech.pegasys.teku.spec.logic.common.helpers.MathHelpers.uint64ToBytes;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.helpers.Predicates;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.PredicatesGloas;

public class PredicatesPq extends PredicatesGloas {
  private final SpecConfigPq specConfigPq;

  public static PredicatesPq required(final Predicates predicates) {
    return predicates
        .toVersionPq()
        .orElseThrow(
            () ->
                new IllegalArgumentException(
                    "Expected PQ predicates but got " + predicates.getClass().getSimpleName()));
  }

  public PredicatesPq(final SpecConfig specConfig) {
    super(specConfig);
    this.specConfigPq = SpecConfigPq.required(specConfig);
  }

  /** The spec's shake256: the first 36 bytes of the SHAKE256 output of {@code data}. */
  public static Bytes shake256(final Bytes data) {
    return Hash.shake256(data, VRF_NODE_SIZE);
  }

  /** The spec's bytes_to_uint16, little-endian. */
  public static int bytesToUInt16(final Bytes data) {
    if (data.size() != 2) {
      throw new IllegalArgumentException("Expected 2 bytes but got " + data.size());
    }
    return (data.get(0) & 0xFF) | ((data.get(1) & 0xFF) << 8);
  }

  /**
   * get_max_effective_balance
   *
   * <p>Bytes 1 and 2 of compounding withdrawal credentials hold the maximum effective balance in
   * ETH (EIP-8148). A value outside [MAX_EFFECTIVE_BALANCE_ELECTRA, MAX_EFFECTIVE_BALANCE_PQ], zero
   * included, means MAX_EFFECTIVE_BALANCE_ELECTRA.
   */
  public UInt64 getMaxEffectiveBalance(final Validator validator) {
    if (!hasCompoundingWithdrawalCredential(validator)) {
      return specConfigPq.getMinActivationBalance();
    }
    final int increments = bytesToUInt16(validator.getWithdrawalCredentials().slice(1, 2));
    final UInt64 maxEffectiveBalance =
        specConfigPq.getEffectiveBalanceIncrement().times(increments);
    if (maxEffectiveBalance.isGreaterThanOrEqualTo(specConfigPq.getMaxEffectiveBalanceElectra())
        && maxEffectiveBalance.isLessThanOrEqualTo(specConfigPq.getMaxEffectiveBalancePq())) {
      return maxEffectiveBalance;
    }
    return specConfigPq.getMaxEffectiveBalanceElectra();
  }

  /** is_partially_withdrawable_validator, with PQ's get_max_effective_balance */
  @Override
  public boolean isPartiallyWithdrawableValidatorEth1CredentialsChecked(
      final Validator validator, final UInt64 balance) {
    final UInt64 maxEffectiveBalance = getMaxEffectiveBalance(validator);
    return validator.getEffectiveBalance().equals(maxEffectiveBalance)
        && balance.isGreaterThan(maxEffectiveBalance);
  }

  /** is_legacy_pubkey: whether a deposit's 48-byte key is a BLS key rather than an XMSS key. */
  public static boolean isLegacyPubkey(final Bytes pubkey) {
    return !pubkey.slice(0, XMSS_DEPOSIT_PREFIX.size()).equals(XMSS_DEPOSIT_PREFIX);
  }

  /** compute_vrf_leaf: the leaf at {@code index} of a VRF tree, committing to {@code secret}. */
  public static Bytes computeVrfLeaf(final Bytes secret, final UInt64 index) {
    return shake256(Bytes.concatenate(VRF_LEAF_DOMAIN, secret, uint64ToBytes(index)));
  }

  /**
   * is_valid_vrf_proof: whether {@code proof} reveals the secret that the leaf at index {@code
   * slot} of the tree under the VRF root of the validator at {@code validatorIndex} commits to. The
   * branch is walked as the spec writes it.
   */
  public boolean isValidVrfProof(
      final BeaconState state,
      final int validatorIndex,
      final UInt64 slot,
      final List<Bytes> proof) {
    return isValidVrfProof(state.getValidators().get(validatorIndex).getVrfRoot(), slot, proof);
  }

  public static boolean isValidVrfProof(
      final Bytes vrfRoot, final UInt64 slot, final List<Bytes> proof) {
    if (proof.size() != VRF_TREE_DEPTH + 1
        || proof.stream().anyMatch(node -> node.size() != VRF_NODE_SIZE)) {
      return false;
    }
    Bytes value = computeVrfLeaf(proof.getFirst(), slot);
    for (int height = 0; height < VRF_TREE_DEPTH; height++) {
      if (((slot.longValue() >>> height) & 1) == 1) {
        value = shake256(Bytes.concatenate(proof.get(height + 1), value));
      } else {
        value = shake256(Bytes.concatenate(value, proof.get(height + 1)));
      }
    }
    return value.equals(vrfRoot);
  }

  @Override
  public Optional<PredicatesPq> toVersionPq() {
    return Optional.of(this);
  }
}
