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

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.BUILDER_INDEX_DEPOSIT_REFUND;
import static tech.pegasys.teku.spec.constants.WithdrawalPrefixes.BUILDER_WITHDRAWAL_BYTE;
import static tech.pegasys.teku.spec.constants.WithdrawalPrefixes.COMPOUNDING_WITHDRAWAL_BYTE;
import static tech.pegasys.teku.spec.constants.WithdrawalPrefixes.ETH1_ADDRESS_WITHDRAWAL_BYTE;

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.ssz.SszMutableList;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszByte;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.electra.MutableBeaconStateElectra;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.PendingValidatorDeposit;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateMutators;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateMutatorsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * PQ's state mutators: the registry is keyed by XMSS keys and VRF roots. Exits and consolidations
 * are Electra's, since PQ no longer removes the Heze PQ registration on exit.
 */
public class BeaconStateMutatorsPq extends BeaconStateMutatorsGloas {
  private final MiscHelpersPq miscHelpersPq;
  private final BeaconStateAccessorsPq beaconStateAccessorsPq;
  private final SchemaDefinitionsPq schemaDefinitionsPq;

  public static BeaconStateMutatorsPq required(final BeaconStateMutators beaconStateMutators) {
    checkArgument(
        beaconStateMutators instanceof BeaconStateMutatorsPq,
        "Expected %s but it was %s",
        BeaconStateMutatorsPq.class,
        beaconStateMutators.getClass());
    return (BeaconStateMutatorsPq) beaconStateMutators;
  }

  public BeaconStateMutatorsPq(
      final SpecConfigPq specConfig,
      final MiscHelpersPq miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors,
      final SchemaDefinitionsPq schemaDefinitions) {
    super(specConfig, miscHelpers, beaconStateAccessors, schemaDefinitions);
    this.miscHelpersPq = miscHelpers;
    this.beaconStateAccessorsPq = beaconStateAccessors;
    this.schemaDefinitionsPq = schemaDefinitions;
  }

  /** Izar has no compounding switch, which queues a validator's excess balance. */
  @Override
  public void queueExcessActiveBalance(
      final MutableBeaconStateElectra state, final int validatorIndex) {
    throw new UnsupportedOperationException("Izar does not queue a validator's excess balance");
  }

  /** Only the Electra upgrade queues a validator's entire balance. */
  @Override
  public void queueEntireBalanceAndResetValidator(
      final MutableBeaconStateElectra state, final int validatorIndex) {
    throw new UnsupportedOperationException("PQ does not queue a validator's entire balance");
  }

  /** add_validator_to_registry, keyed by an XMSS key and a VRF root. */
  public void addValidatorToRegistry(
      final MutableBeaconState state, final PendingValidatorDeposit deposit) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    statePq.getValidators().append(miscHelpersPq.getValidatorFromDeposit(deposit));
    statePq.getBalances().appendElement(deposit.getAmount());
    statePq.getPreviousEpochParticipation().append(SszByte.ZERO);
    statePq.getCurrentEpochParticipation().append(SszByte.ZERO);
    statePq.getInactivityScores().append(SszUInt64.ZERO);
  }

  @Override
  public void addValidatorToRegistry(
      final MutableBeaconState state,
      final BLSPublicKey pubkey,
      final Bytes32 withdrawalCredentials,
      final UInt64 amount) {
    throw new UnsupportedOperationException("A PQ validator is added with an XMSS key");
  }

  /** add_builder_to_registry, keyed by an XMSS key. */
  public void addBuilderToRegistry(
      final MutableBeaconState state,
      final XmssPublicKey pubkey,
      final int version,
      final Eth1Address executionAddress,
      final UInt64 amount,
      final UInt64 slot) {
    final UInt64 index = beaconStateAccessorsPq.getIndexForNewBuilder(state);
    final Builder builder =
        new BuilderPq(
            pubkey,
            version,
            executionAddress,
            amount,
            miscHelpers.computeEpochAtSlot(slot),
            FAR_FUTURE_EPOCH);
    final SszMutableList<Builder> builders = MutableBeaconStatePq.required(state).getBuilders();
    if (index.isGreaterThanOrEqualTo(builders.size())) {
      builders.append(builder);
    } else {
      builders.set(index.intValue(), builder);
    }
  }

  @Override
  public void addBuilderToRegistry(
      final MutableBeaconState state,
      final BLSPublicKey pubkey,
      final int version,
      final Eth1Address executionAddress,
      final UInt64 amount,
      final UInt64 slot) {
    throw new UnsupportedOperationException("A PQ builder is added with an XMSS key");
  }

  /**
   * queue_legacy_deposit_refund: refund a deposit of the contracts from before Izar to the
   * execution address in {@code withdrawalCredentials}. Other credentials name no address and get
   * no refund.
   */
  public void queueLegacyDepositRefund(
      final MutableBeaconStatePq state, final Bytes32 withdrawalCredentials, final UInt64 amount) {
    switch (withdrawalCredentials.get(0)) {
      case ETH1_ADDRESS_WITHDRAWAL_BYTE, COMPOUNDING_WITHDRAWAL_BYTE, BUILDER_WITHDRAWAL_BYTE ->
          state
              .getBuilderPendingWithdrawals()
              .append(
                  schemaDefinitionsPq
                      .getBuilderPendingWithdrawalSchema()
                      .create(
                          Eth1Address.fromBytes(withdrawalCredentials.slice(12)),
                          amount,
                          BUILDER_INDEX_DEPOSIT_REFUND));
      default -> {}
    }
  }
}
