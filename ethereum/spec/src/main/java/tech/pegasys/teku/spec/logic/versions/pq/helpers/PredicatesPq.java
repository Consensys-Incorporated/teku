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
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.helpers.Predicates;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.PredicatesGloas;

public class PredicatesPq extends PredicatesGloas {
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
  }

  /**
   * has_execution_address, which the sweep checks in place of execution credentials: Izar pays to a
   * non-zero execution address.
   */
  @Override
  public boolean hasExecutionWithdrawalCredential(final Validator validator) {
    return !validator.getExecutionAddress().equals(Eth1Address.ZERO);
  }

  /** is_partially_withdrawable_validator, past the address check: swept above its own maximum. */
  @Override
  public boolean isPartiallyWithdrawableValidatorEth1CredentialsChecked(
      final Validator validator, final UInt64 balance) {
    final UInt64 maxEffectiveBalance = validator.getMaxEffectiveBalance();
    return validator.getEffectiveBalance().equals(maxEffectiveBalance)
        && balance.isGreaterThan(maxEffectiveBalance);
  }

  /** The spec's shake256: the first 40 bytes of the SHAKE256 output of {@code data}. */
  public static Bytes shake256(final Bytes data) {
    return Hash.shake256(data, VRF_NODE_SIZE);
  }

  /**
   * is_legacy_pubkey: whether a 48-byte key is a BLS key rather than an XMSS key. A BLS key must be
   * compressed: its top bit is set, so it never starts with {@code XMSS_DEPOSIT_PREFIX}.
   */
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
