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

package tech.pegasys.teku.spec.datastructures.state;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.ssz.SszContainer;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * A validator in the registry. {@link ValidatorPhase0} is the BLS-keyed validator of every fork up
 * to Heze. Izar's validator, {@link ValidatorPq}, is keyed by a leanXMSS public key and has an
 * execution address and a maximum effective balance in place of withdrawal credentials. Getters a
 * kind lacks throw.
 */
public interface Validator extends SszContainer {

  /**
   * Returns compressed BLS public key bytes
   *
   * <p>{@link BLSPublicKey} instance can be created with {@link
   * BLSPublicKey#fromBytesCompressed(Bytes48)} method. However this method is pretty 'expensive'
   * and the preferred way would be to use {@link Spec#getValidatorPubKey(BeaconState, UInt64)} if
   * the {@link BeaconState} instance and validator index is available
   *
   * @throws UnsupportedOperationException for a PQ validator, which has no BLS key
   */
  Bytes48 getPubkeyBytes();

  /**
   * @throws UnsupportedOperationException for a PQ validator, which has no BLS key
   */
  BLSPublicKey getPublicKey();

  /**
   * @throws UnsupportedOperationException for a BLS-keyed validator, which has no XMSS key
   */
  default XmssPublicKey getXmssPublicKey() {
    throw new UnsupportedOperationException("A BLS-keyed validator has no XMSS public key");
  }

  /**
   * The root of the validator's VRF tree, the spec's {@code vrf_root}.
   *
   * @throws UnsupportedOperationException for a BLS-keyed validator, which has no VRF tree
   */
  default Bytes getVrfRoot() {
    throw new UnsupportedOperationException("A BLS-keyed validator has no VRF root");
  }

  /**
   * @throws UnsupportedOperationException for an Izar validator, which has none
   */
  Bytes32 getWithdrawalCredentials();

  /**
   * Izar's {@code execution_address}.
   *
   * @throws UnsupportedOperationException for a BLS-keyed validator
   */
  default Eth1Address getExecutionAddress() {
    throw new UnsupportedOperationException("A BLS-keyed validator has no execution address");
  }

  /**
   * Izar's {@code max_effective_balance}, the validator's sweep threshold.
   *
   * @throws UnsupportedOperationException for a BLS-keyed validator, whose maximum comes from its
   *     credentials
   */
  default UInt64 getMaxEffectiveBalance() {
    throw new UnsupportedOperationException(
        "A BLS-keyed validator has no max_effective_balance field");
  }

  UInt64 getEffectiveBalance();

  boolean isSlashed();

  UInt64 getActivationEligibilityEpoch();

  UInt64 getActivationEpoch();

  UInt64 getExitEpoch();

  UInt64 getWithdrawableEpoch();

  Validator withEffectiveBalance(UInt64 effectiveBalance);

  Validator withSlashed(boolean slashed);

  Validator withActivationEligibilityEpoch(UInt64 activationEligibilityEpoch);

  Validator withActivationEpoch(UInt64 activationEpoch);

  Validator withExitEpoch(UInt64 exitEpoch);

  Validator withWithdrawableEpoch(UInt64 withdrawableEpoch);

  /**
   * @throws UnsupportedOperationException for an Izar validator, which has none
   */
  Validator withWithdrawalCredentials(Bytes32 withdrawalCredentials);

  /**
   * @throws UnsupportedOperationException for a BLS-keyed validator
   */
  default Validator withMaxEffectiveBalance(final UInt64 maxEffectiveBalance) {
    throw new UnsupportedOperationException(
        "A BLS-keyed validator has no max_effective_balance field");
  }
}
