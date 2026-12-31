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

import static com.google.common.base.Preconditions.checkState;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.PQ_VALIDATOR_VERSION;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.ValidatorPhase0;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Builds random validators. From an Izar genesis they are Izar validators, keyed by an XMSS key and
 * a VRF root rather than a BLS key, with an execution address and a maximum effective balance in
 * place of withdrawal credentials.
 */
public class ValidatorBuilder {

  private final DataStructureUtil dataStructureUtil;
  private final boolean pq;
  private BLSPublicKey publicKey;
  private XmssPublicKey xmssPublicKey;
  private Bytes vrfRoot;
  private Bytes32 withdrawalCredentials;
  private Eth1Address executionAddress;
  private UInt64 maxEffectiveBalance;
  private UInt64 effectiveBalance;
  private boolean slashed = false;
  private UInt64 activationEligibilityEpoch = FAR_FUTURE_EPOCH;
  private UInt64 activationEpoch = FAR_FUTURE_EPOCH;
  private UInt64 exitEpoch = FAR_FUTURE_EPOCH;
  private UInt64 withdrawableEpoch = FAR_FUTURE_EPOCH;

  public ValidatorBuilder(final Spec spec, final DataStructureUtil dataStructureUtil) {
    this.dataStructureUtil = dataStructureUtil;
    this.pq = spec.getGenesisSpec().getMilestone().isGreaterThanOrEqualTo(SpecMilestone.IZAR);
    if (pq) {
      this.xmssPublicKey = dataStructureUtil.randomXmssPublicKey();
      this.vrfRoot = dataStructureUtil.randomVrfRoot();
      this.executionAddress = dataStructureUtil.randomEth1Address();
      this.maxEffectiveBalance = spec.getGenesisSpec().getConfig().getMaxEffectiveBalance();
    } else {
      this.publicKey = dataStructureUtil.randomPublicKey();
    }
    this.withdrawalCredentials = dataStructureUtil.randomBytes32();
    this.effectiveBalance = spec.getGenesisSpec().getConfig().getMaxEffectiveBalance();
  }

  public ValidatorBuilder publicKey(final BLSPublicKey publicKey) {
    checkState(!pq, "An Izar validator has no BLS public key");
    this.publicKey = publicKey;
    return this;
  }

  public ValidatorBuilder xmssPublicKey(final XmssPublicKey xmssPublicKey) {
    checkState(pq, "Only an Izar validator has an XMSS public key");
    this.xmssPublicKey = xmssPublicKey;
    return this;
  }

  public ValidatorBuilder vrfRoot(final Bytes vrfRoot) {
    checkState(pq, "Only an Izar validator has a VRF root");
    this.vrfRoot = vrfRoot;
    return this;
  }

  public ValidatorBuilder executionAddress(final Eth1Address executionAddress) {
    checkState(pq, "Only an Izar validator has an execution address");
    this.executionAddress = executionAddress;
    return this;
  }

  public ValidatorBuilder maxEffectiveBalance(final UInt64 maxEffectiveBalance) {
    checkState(pq, "Only an Izar validator has a max_effective_balance");
    this.maxEffectiveBalance = maxEffectiveBalance;
    return this;
  }

  public ValidatorBuilder withdrawalCredentials(final Bytes32 withdrawalCredentials) {
    this.withdrawalCredentials = withdrawalCredentials;
    return this;
  }

  public ValidatorBuilder withRandomEth1WithdrawalCredentials() {
    this.withdrawalCredentials = dataStructureUtil.randomEth1WithdrawalCredentials();
    return this;
  }

  public ValidatorBuilder withRandomCompoundingWithdrawalCredentials() {
    this.withdrawalCredentials = dataStructureUtil.randomCompoundingWithdrawalCredentials();
    return this;
  }

  public ValidatorBuilder withRandomBlsWithdrawalCredentials() {
    this.withdrawalCredentials = dataStructureUtil.randomBlsWithdrawalCredentials();
    return this;
  }

  public ValidatorBuilder effectiveBalance(final UInt64 effectiveBalance) {
    this.effectiveBalance = effectiveBalance;
    return this;
  }

  public ValidatorBuilder slashed(final boolean slashed) {
    this.slashed = slashed;
    return this;
  }

  public ValidatorBuilder activationEligibilityEpoch(final UInt64 activationEligibilityEpoch) {
    this.activationEligibilityEpoch = activationEligibilityEpoch;
    return this;
  }

  public ValidatorBuilder activationEpoch(final UInt64 activationEpoch) {
    this.activationEpoch = activationEpoch;
    return this;
  }

  public ValidatorBuilder exitEpoch(final UInt64 exitEpoch) {
    this.exitEpoch = exitEpoch;
    return this;
  }

  public ValidatorBuilder withdrawableEpoch(final UInt64 withdrawableEpoch) {
    this.withdrawableEpoch = withdrawableEpoch;
    return this;
  }

  public Validator build() {
    if (pq) {
      return new ValidatorPq(
          PQ_VALIDATOR_VERSION,
          xmssPublicKey,
          vrfRoot,
          executionAddress,
          maxEffectiveBalance,
          effectiveBalance,
          slashed,
          activationEligibilityEpoch,
          activationEpoch,
          exitEpoch,
          withdrawableEpoch);
    }
    return new ValidatorPhase0(
        publicKey,
        withdrawalCredentials,
        effectiveBalance,
        slashed,
        activationEligibilityEpoch,
        activationEpoch,
        exitEpoch,
        withdrawableEpoch);
  }
}
