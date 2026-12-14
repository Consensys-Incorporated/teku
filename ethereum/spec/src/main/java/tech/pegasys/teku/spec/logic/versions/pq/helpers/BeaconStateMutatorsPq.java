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
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszMutableList;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszByte;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.MutableBeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.electra.MutableBeaconStateElectra;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszSignature;
import tech.pegasys.teku.spec.logic.common.helpers.BeaconStateMutators;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateMutatorsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * PQ's state mutators: the registry is keyed by XMSS keys and VRF roots. Exits and consolidations
 * are Electra's, since PQ no longer removes the Heze PQ registration on exit.
 */
public class BeaconStateMutatorsPq extends BeaconStateMutatorsGloas {
  // An XMSS deposit's signature field: all zero for a balance the beacon chain queues itself
  private static final Bytes ZERO_SIGNATURE =
      Bytes.wrap(new byte[BLSSignature.SSZ_BLS_SIGNATURE_SIZE]);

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

  /**
   * queue_excess_active_balance: the queued deposit names the validator by its prefixed XMSS key
   * and carries an all-zero signature.
   */
  @Override
  public void queueExcessActiveBalance(
      final MutableBeaconStateElectra state, final int validatorIndex) {
    final UInt64 balance = state.getBalances().getElement(validatorIndex);
    final UInt64 minActivationBalance =
        specConfig.toVersionElectra().orElseThrow().getMinActivationBalance();
    if (!balance.isGreaterThan(minActivationBalance)) {
      return;
    }
    state.getBalances().setElement(validatorIndex, minActivationBalance);
    final Validator validator = state.getValidators().get(validatorIndex);
    state
        .getPendingDeposits()
        .append(
            createPendingDeposit(
                Bytes48.wrap(
                    Bytes.concatenate(XMSS_DEPOSIT_PREFIX, validator.getXmssPublicKey().toBytes())),
                validator.getWithdrawalCredentials(),
                balance.minus(minActivationBalance),
                ZERO_SIGNATURE,
                SpecConfig.GENESIS_SLOT));
  }

  /** Only the Electra upgrade queues a validator's entire balance. */
  @Override
  public void queueEntireBalanceAndResetValidator(
      final MutableBeaconStateElectra state, final int validatorIndex) {
    throw new UnsupportedOperationException("PQ does not queue a validator's entire balance");
  }

  /** add_validator_to_registry, keyed by an XMSS key and a VRF root. */
  public void addValidatorToRegistry(
      final MutableBeaconState state,
      final XmssPublicKey pubkey,
      final Bytes vrfRoot,
      final Bytes32 withdrawalCredentials,
      final UInt64 amount) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    statePq
        .getValidators()
        .append(
            miscHelpersPq.getValidatorFromDeposit(pubkey, vrfRoot, withdrawalCredentials, amount));
    statePq.getBalances().appendElement(amount);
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

  /** remove_validator_preregistration */
  public void removeValidatorPreregistration(
      final MutableBeaconState state, final XmssPublicKey pubkey) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    final SszList<ValidatorPreregistration> remaining =
        statePq.getValidatorPreregistrations().stream()
            .filter(preregistration -> !preregistration.getXmssPublicKey().equals(pubkey))
            .collect(statePq.getValidatorPreregistrations().getSchema().collector());
    statePq.setValidatorPreregistrations(remaining);
  }

  /** remove_builder_preregistration */
  public void removeBuilderPreregistration(
      final MutableBeaconState state, final XmssPublicKey pubkey) {
    final MutableBeaconStatePq statePq = MutableBeaconStatePq.required(state);
    final SszList<BuilderPreregistration> remaining =
        statePq.getBuilderPreregistrations().stream()
            .filter(preregistration -> !preregistration.getXmssPublicKey().equals(pubkey))
            .collect(statePq.getBuilderPreregistrations().getSchema().collector());
    statePq.setBuilderPreregistrations(remaining);
  }

  /** A pending deposit with raw key and signature bytes, as PQ's deposits carry them. */
  public PendingDeposit createPendingDeposit(
      final Bytes48 pubkey,
      final Bytes32 withdrawalCredentials,
      final UInt64 amount,
      final Bytes signature,
      final UInt64 slot) {
    return schemaDefinitionsPq
        .getPendingDepositSchema()
        .create(
            new SszPublicKey(pubkey),
            SszBytes32.of(withdrawalCredentials),
            SszUInt64.of(amount),
            new SszSignature(BLSSignature.fromBytesCompressed(signature)),
            SszUInt64.of(slot));
  }
}
