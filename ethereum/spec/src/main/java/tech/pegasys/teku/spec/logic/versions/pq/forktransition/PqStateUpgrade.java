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

package tech.pegasys.teku.spec.logic.versions.pq.forktransition;

import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.BLS_VALIDATOR_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.COMPOUNDING_VALIDATOR_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.ETH1_VALIDATOR_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.PQ_VALIDATOR_VERSION;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_PUBKEY_SIZE;
import static tech.pegasys.teku.spec.constants.PqConstants.ZERO_VRF_ROOT;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64Vector;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszUInt64VectorSchema;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingConsolidation;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingPartialWithdrawal;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.BuilderPendingPayment;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.BuilderPendingWithdrawal;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.BuilderPqRegistration;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.ValidatorPqRegistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszSignature;
import tech.pegasys.teku.spec.logic.common.forktransition.StateUpgrade;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateAccessorsGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.MiscHelpersGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.PredicatesGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch.AttestingSets;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * upgrade_to_izar of consensus-specs v1.7.2, with the attesting sets of EIP-8558. The Heze state is
 * read with Heze's helpers: Izar's take the active validators from the attesting sets and the
 * maximum effective balance from the validator.
 */
public class PqStateUpgrade implements StateUpgrade<BeaconStatePq> {

  private final SpecConfigPq config;
  private final SchemaDefinitionsPq schemaDefinitions;
  private final MiscHelpersPq miscHelpers;
  private final BeaconStateAccessorsPq beaconStateAccessors;
  private final AttestingSets attestingSets;
  private final PredicatesGloas hezePredicates;
  private final MiscHelpersGloas hezeMiscHelpers;
  private final BeaconStateAccessorsGloas hezeBeaconStateAccessors;

  public PqStateUpgrade(
      final SpecConfigPq config,
      final SchemaDefinitionsPq schemaDefinitions,
      final MiscHelpersPq miscHelpers,
      final BeaconStateAccessorsPq beaconStateAccessors) {
    this.config = config;
    this.schemaDefinitions = schemaDefinitions;
    this.miscHelpers = miscHelpers;
    this.beaconStateAccessors = beaconStateAccessors;
    this.attestingSets =
        new AttestingSets(config, miscHelpers, beaconStateAccessors, schemaDefinitions);
    this.hezePredicates = new PredicatesGloas(config);
    this.hezeMiscHelpers = new MiscHelpersGloas(config, hezePredicates, schemaDefinitions);
    this.hezeBeaconStateAccessors =
        new BeaconStateAccessorsGloas(config, schemaDefinitions, hezePredicates, hezeMiscHelpers);
  }

  @Override
  public BeaconStatePq upgrade(final BeaconState preState) {
    final BeaconStateHeze pre = BeaconStateHeze.required(preState);
    final UInt64 epoch = hezeBeaconStateAccessors.getCurrentEpoch(pre);
    final List<ValidatorPq> validators = upgradeValidators(pre);
    final List<UInt64> balances = new ArrayList<>(pre.getBalances().asListUnboxed());
    final boolean[] legacy = new boolean[validators.size()];
    for (int index = 0; index < validators.size(); index++) {
      legacy[index] =
          validators
              .get(index)
              .getXmssPublicKey()
              .equals(
                  MiscHelpersPq.computeLegacyXmssPubkey(
                      pre.getValidators().get(index).getPubkeyBytes()));
    }
    processConsolidations(pre, epoch, validators, balances, legacy);
    initiateLegacyValidatorExits(pre, epoch, validators, legacy);
    processEffectiveBalanceUpdates(validators, balances);
    final Map<Bytes48, Bytes> builderRegistrations = getEligibleBuilderPqRegistrations(pre);
    final UInt64 quorum = hezeBeaconStateAccessors.getBuilderPaymentQuorumThreshold(pre);

    return BeaconStatePq.required(schemaDefinitions.getBeaconStateSchema().createEmpty())
        .updatedPq(
            state -> {
              state.setGenesisTime(pre.getGenesisTime());
              state.setGenesisValidatorsRoot(pre.getGenesisValidatorsRoot());
              state.setSlot(pre.getSlot());
              state.setFork(
                  new Fork(pre.getFork().getCurrentVersion(), config.getIzarForkVersion(), epoch));
              state.setLatestBlockHeader(pre.getLatestBlockHeader());
              state.setBlockRoots(pre.getBlockRoots());
              state.setStateRoots(pre.getStateRoots());
              state.setHistoricalRoots(pre.getHistoricalRoots());
              state.setValidators(
                  state
                      .getBeaconStateSchema()
                      .getValidatorsSchema()
                      .createFromElements(validators));
              state.setBalances(pre.getBalances());
              for (int index = 0; index < balances.size(); index++) {
                if (!balances.get(index).equals(pre.getBalances().getElement(index))) {
                  state.getBalances().setElement(index, balances.get(index));
                }
              }
              state.setRandaoMixes(pre.getRandaoMixes());
              state.setSlashings(pre.getSlashings());
              state.setPreviousEpochParticipation(pre.getPreviousEpochParticipation());
              state.setCurrentEpochParticipation(pre.getCurrentEpochParticipation());
              state.setJustificationBits(pre.getJustificationBits());
              state.setPreviousJustifiedCheckpoint(pre.getPreviousJustifiedCheckpoint());
              state.setCurrentJustifiedCheckpoint(pre.getCurrentJustifiedCheckpoint());
              state.setFinalizedCheckpoint(pre.getFinalizedCheckpoint());
              state.setInactivityScores(pre.getInactivityScores());
              state.setLatestBlockHash(pre.getLatestBlockHash());
              state.setNextWithdrawalIndex(pre.getNextWithdrawalIndex());
              state.setNextWithdrawalValidatorIndex(pre.getNextWithdrawalValidatorIndex());
              state.setHistoricalSummaries(pre.getHistoricalSummaries());
              state.setDepositBalanceToConsume(pre.getDepositBalanceToConsume());
              state.setExitBalanceToConsume(pre.getExitBalanceToConsume());
              state.setEarliestExitEpoch(pre.getEarliestExitEpoch());
              state.setConsolidationBalanceToConsume(pre.getConsolidationBalanceToConsume());
              state.setEarliestConsolidationEpoch(pre.getEarliestConsolidationEpoch());
              state.setPendingDeposits(processLegacyDeposits(pre, validators));
              state.setPendingPartialWithdrawals(
                  pre.getPendingPartialWithdrawals().stream()
                      .filter(withdrawal -> !legacy[withdrawal.getValidatorIndex().intValue()])
                      .collect(pre.getPendingPartialWithdrawals().getSchema().collector()));
              state.setBuilders(upgradeBuilders(pre, epoch, builderRegistrations));
              state.setNextWithdrawalBuilderIndex(pre.getNextWithdrawalBuilderIndex());
              state.setExecutionPayloadAvailability(pre.getExecutionPayloadAvailability());
              state.setBuilderPendingPayments(
                  computeBuilderPendingPayments(pre, builderRegistrations.keySet()));
              state.setBuilderPendingWithdrawals(
                  computeBuilderPendingWithdrawals(pre, builderRegistrations.keySet(), quorum));
              state.setLatestExecutionPayloadBid(pre.getLatestExecutionPayloadBid());
              state.setPayloadExpectedWithdrawals(pre.getPayloadExpectedWithdrawals());

              attestingSets.initializeAttestingSets(state);
              state.setProposerLookahead(computeProposerLookahead(state, epoch));
              state.setPtcWindow(computePtcWindow(state, pre, epoch));
            });
  }

  /**
   * get_upgrade_sweep_threshold: the registered threshold, or the maximum effective balance when
   * that is out of range, raised to the effective balance.
   */
  private UInt64 getUpgradeSweepThreshold(
      final BeaconStateHeze pre, final ValidatorPqRegistration registration) {
    final Validator validator =
        pre.getValidators().get(registration.getValidatorIndex().intValue());
    UInt64 sweepThreshold =
        config.getEffectiveBalanceIncrement().times(registration.getSweepThreshold());
    if (sweepThreshold.isLessThan(config.getMinActivationBalance())
        || sweepThreshold.isGreaterThan(config.getMaxEffectiveBalanceIzar())) {
      sweepThreshold = hezeMiscHelpers.getMaxEffectiveBalance(validator);
    }
    return sweepThreshold.max(validator.getEffectiveBalance());
  }

  /**
   * upgrade_validators_to_izar: every validator gets a key derived from its BLS key, a zero VRF
   * root and the version of its withdrawal credentials, then one with a finalized registration for
   * itself takes its keys and sweep threshold from it and becomes a PQ validator.
   */
  private List<ValidatorPq> upgradeValidators(final BeaconStateHeze pre) {
    final SszList<Validator> preValidators = pre.getValidators();
    final List<ValidatorPq> validators = new ArrayList<>(preValidators.size());
    for (final Validator validator : preValidators) {
      final Eth1Address executionAddress =
          hezePredicates.hasExecutionWithdrawalCredential(validator)
              ? Eth1Address.fromBytes(validator.getWithdrawalCredentials().slice(12))
              : Eth1Address.ZERO;
      validators.add(
          new ValidatorPq(
              getLegacyVersion(validator),
              MiscHelpersPq.computeLegacyXmssPubkey(validator.getPubkeyBytes()),
              ZERO_VRF_ROOT,
              executionAddress,
              hezeMiscHelpers.getMaxEffectiveBalance(validator),
              validator.getEffectiveBalance(),
              validator.isSlashed(),
              validator.getActivationEligibilityEpoch(),
              validator.getActivationEpoch(),
              validator.getExitEpoch(),
              validator.getWithdrawableEpoch()));
    }
    final UInt64 finalizedSlot = getFinalizedSlot(pre);
    for (final ValidatorPqRegistration registration : pre.getValidatorPqRegistrations()) {
      if (registration.getSlot().isGreaterThan(finalizedSlot)
          || !registration.isSelfRegistration()) {
        continue;
      }
      final int index = registration.getValidatorIndex().intValue();
      final ValidatorPq validator = validators.get(index);
      validators.set(
          index,
          new ValidatorPq(
              PQ_VALIDATOR_VERSION,
              registration.getXmssPublicKey(),
              registration.getPqData().slice(XMSS_PUBKEY_SIZE),
              validator.getExecutionAddress(),
              getUpgradeSweepThreshold(pre, registration),
              validator.getEffectiveBalance(),
              validator.isSlashed(),
              validator.getActivationEligibilityEpoch(),
              validator.getActivationEpoch(),
              validator.getExitEpoch(),
              validator.getWithdrawableEpoch()));
    }
    return validators;
  }

  /** The version of a validator that registered no XMSS key: that of its withdrawal credentials. */
  private int getLegacyVersion(final Validator validator) {
    if (hezePredicates.hasCompoundingWithdrawalCredential(validator)) {
      return COMPOUNDING_VALIDATOR_VERSION;
    }
    return hezePredicates.hasEth1WithdrawalCredential(validator)
        ? ETH1_VALIDATOR_VERSION
        : BLS_VALIDATOR_VERSION;
  }

  private UInt64 getFinalizedSlot(final BeaconStateHeze pre) {
    return hezeMiscHelpers.computeStartSlotAtEpoch(pre.getFinalizedCheckpoint().getEpoch());
  }

  private record Consolidation(int source, int target) {}

  /**
   * process_consolidations: the pending consolidations in queue order, then the finalized
   * registrations of non-exiting validators for another, in list order. Each valid one moves as
   * much as fits below the target's sweep threshold.
   */
  private void processConsolidations(
      final BeaconStateHeze pre,
      final UInt64 epoch,
      final List<ValidatorPq> validators,
      final List<UInt64> balances,
      final boolean[] legacy) {
    final List<Consolidation> consolidations = new ArrayList<>();
    for (final PendingConsolidation consolidation : pre.getPendingConsolidations()) {
      consolidations.add(
          new Consolidation(consolidation.getSourceIndex(), consolidation.getTargetIndex()));
    }
    final UInt64 finalizedSlot = getFinalizedSlot(pre);
    for (final ValidatorPqRegistration registration : pre.getValidatorPqRegistrations()) {
      final int source = registration.getValidatorIndex().intValue();
      if (registration.getSlot().isGreaterThan(finalizedSlot)
          || registration.isSelfRegistration()
          || !pre.getValidators().get(source).getExitEpoch().equals(FAR_FUTURE_EPOCH)) {
        continue;
      }
      consolidations.add(new Consolidation(source, registration.getTargetIndex().intValue()));
    }
    if (consolidations.isEmpty()) {
      return;
    }

    final Map<Integer, UInt64> lockedBalances = new HashMap<>();
    for (final PendingPartialWithdrawal withdrawal : pre.getPendingPartialWithdrawals()) {
      lockedBalances.merge(
          withdrawal.getValidatorIndex().intValue(), withdrawal.getAmount(), UInt64::plus);
    }
    for (final Consolidation consolidation : consolidations) {
      final int source = consolidation.source();
      final int target = consolidation.target();
      final ValidatorPq sourceValidator = validators.get(source);
      final ValidatorPq targetValidator = validators.get(target);
      // is_valid_consolidation
      if (sourceValidator.getActivationEpoch().isGreaterThan(epoch)
          || sourceValidator.isSlashed()
          || !targetValidator.getExitEpoch().equals(FAR_FUTURE_EPOCH)
          || legacy[target]) {
        continue;
      }
      // apply_consolidation
      final UInt64 targetCapacity =
          targetValidator.getMaxEffectiveBalance().minusMinZero(balances.get(target));
      final UInt64 unlockedBalance =
          balances.get(source).minusMinZero(lockedBalances.getOrDefault(source, UInt64.ZERO));
      final UInt64 amount = targetCapacity.min(unlockedBalance);
      balances.set(source, balances.get(source).minusMinZero(amount));
      balances.set(target, balances.get(target).plus(amount));
    }
  }

  /**
   * initiate_legacy_validator_exits: a legacy validator that is neither slashed nor withdrawable
   * exits at the upgrade epoch at the latest and is withdrawable no earlier than
   * UNREGISTERED_VALIDATOR_WITHDRAWABILITY_DELAY epochs later.
   */
  private void initiateLegacyValidatorExits(
      final BeaconStateHeze pre,
      final UInt64 epoch,
      final List<ValidatorPq> validators,
      final boolean[] legacy) {
    final UInt64 withdrawableEpoch =
        epoch.plus(config.getUnregisteredValidatorWithdrawabilityDelay());
    for (int index = 0; index < validators.size(); index++) {
      final Validator preValidator = pre.getValidators().get(index);
      if (!legacy[index]
          || preValidator.isSlashed()
          || preValidator.getWithdrawableEpoch().isLessThan(epoch)) {
        continue;
      }
      validators.set(
          index,
          validators
              .get(index)
              .withExitEpoch(preValidator.getExitEpoch().min(epoch))
              .withWithdrawableEpoch(
                  preValidator.getExitEpoch().equals(FAR_FUTURE_EPOCH)
                      ? withdrawableEpoch
                      : preValidator.getWithdrawableEpoch().max(withdrawableEpoch)));
    }
  }

  /** process_effective_balance_updates of Izar, capped at the validator's maximum. */
  private void processEffectiveBalanceUpdates(
      final List<ValidatorPq> validators, final List<UInt64> balances) {
    final UInt64 hysteresisIncrement =
        config.getEffectiveBalanceIncrement().dividedBy(config.getHysteresisQuotient());
    final UInt64 downwardThreshold =
        hysteresisIncrement.times(config.getHysteresisDownwardMultiplier());
    final UInt64 upwardThreshold =
        hysteresisIncrement.times(config.getHysteresisUpwardMultiplier());
    for (int index = 0; index < validators.size(); index++) {
      final ValidatorPq validator = validators.get(index);
      final UInt64 balance = balances.get(index);
      final UInt64 effectiveBalance = validator.getEffectiveBalance();
      if (balance.plus(downwardThreshold).isLessThan(effectiveBalance)
          || effectiveBalance.plus(upwardThreshold).isLessThan(balance)) {
        validators.set(
            index,
            validator.withEffectiveBalance(
                balance
                    .minus(balance.mod(config.getEffectiveBalanceIncrement()))
                    .min(validator.getMaxEffectiveBalance())));
      }
    }
  }

  /**
   * get_eligible_builder_pq_registrations: the PQ data of the registrations of builders that have
   * not initiated an exit, by builder key.
   */
  private static Map<Bytes48, Bytes> getEligibleBuilderPqRegistrations(final BeaconStateHeze pre) {
    final Set<Bytes48> notExitingBuilders = new HashSet<>();
    for (final Builder builder : pre.getBuilders()) {
      if (builder.getWithdrawableEpoch().equals(FAR_FUTURE_EPOCH)) {
        notExitingBuilders.add(builder.getPublicKey().toBytesCompressed());
      }
    }
    final Map<Bytes48, Bytes> registrations = new HashMap<>();
    for (final BuilderPqRegistration registration : pre.getBuilderPqRegistrations()) {
      final Bytes48 pubkey = registration.getBuilderPubkey().toBytesCompressed();
      if (notExitingBuilders.contains(pubkey)) {
        registrations.put(pubkey, registration.getPqData());
      }
    }
    return registrations;
  }

  /**
   * upgrade_builders_to_izar: a registered builder takes its key from its registration; any other
   * gets a key derived from its BLS key and is exited.
   */
  private SszList<Builder> upgradeBuilders(
      final BeaconStateHeze pre, final UInt64 epoch, final Map<Bytes48, Bytes> registrations) {
    final List<Builder> builders = new ArrayList<>(pre.getBuilders().size());
    for (final Builder builder : pre.getBuilders()) {
      final Bytes48 pubkey = builder.getPublicKey().toBytesCompressed();
      final Bytes pqData = registrations.get(pubkey);
      builders.add(
          new BuilderPq(
              pqData != null
                  ? XmssPublicKey.fromBytes(pqData)
                  : MiscHelpersPq.computeLegacyXmssPubkey(pubkey),
              builder.getVersion(),
              builder.getExecutionAddress(),
              builder.getBalance(),
              builder.getDepositEpoch(),
              pqData != null
                  ? builder.getWithdrawableEpoch()
                  : builder.getWithdrawableEpoch().min(epoch)));
    }
    return BeaconStateSchemaPq.required(schemaDefinitions.getBeaconStateSchema())
        .getBuildersSchema()
        .createFromElements(builders);
  }

  /**
   * process_legacy_deposits: a deposit for an existing validator names its XMSS key, one naming a
   * new legacy key is kept, and one naming an XMSS key is removed.
   */
  private SszList<PendingDeposit> processLegacyDeposits(
      final BeaconStateHeze pre, final List<ValidatorPq> validators) {
    final Map<Bytes48, Integer> validatorIndices = new HashMap<>();
    final SszList<Validator> preValidators = pre.getValidators();
    for (int index = preValidators.size() - 1; index >= 0; index--) {
      validatorIndices.put(preValidators.get(index).getPubkeyBytes(), index);
    }
    final List<PendingDeposit> pendingDeposits = new ArrayList<>();
    for (final PendingDeposit deposit : pre.getPendingDeposits()) {
      final Integer index = validatorIndices.get(deposit.getPublicKeyBytes());
      final Bytes48 pubkey;
      if (index != null) {
        pubkey =
            Bytes48.wrap(
                Bytes.concatenate(
                    XMSS_DEPOSIT_PREFIX, validators.get(index).getXmssPublicKey().toBytes()));
      } else if (PredicatesPq.isLegacyPubkey(deposit.getPublicKeyBytes())) {
        pubkey = deposit.getPublicKeyBytes();
      } else {
        continue;
      }
      pendingDeposits.add(
          schemaDefinitions
              .getPendingDepositSchema()
              .create(
                  new SszPublicKey(pubkey),
                  SszBytes32.of(deposit.getWithdrawalCredentials()),
                  SszUInt64.of(deposit.getAmount()),
                  new SszSignature(deposit.getSignature()),
                  SszUInt64.of(deposit.getSlot())));
    }
    return schemaDefinitions.getPendingDepositsSchema().createFromElements(pendingDeposits);
  }

  /**
   * compute_builder_pending_withdrawals: the pending withdrawals, and the pending payments of
   * unregistered builders that reached the quorum.
   */
  private SszList<BuilderPendingWithdrawal> computeBuilderPendingWithdrawals(
      final BeaconStateHeze pre, final Set<Bytes48> registeredBuilders, final UInt64 quorum) {
    final List<BuilderPendingWithdrawal> withdrawals =
        new ArrayList<>(pre.getBuilderPendingWithdrawals().asList());
    for (final BuilderPendingPayment payment : pre.getBuilderPendingPayments()) {
      if (payment.getWithdrawal().getAmount().isZero()) {
        continue;
      }
      if (!isRegisteredBuilder(pre, payment, registeredBuilders)
          && payment.getWeight().isGreaterThanOrEqualTo(quorum)) {
        withdrawals.add(payment.getWithdrawal());
      }
    }
    return schemaDefinitions.getBuilderPendingWithdrawalsSchema().createFromElements(withdrawals);
  }

  /** compute_builder_pending_payments: the pending payments of unregistered builders cleared. */
  private SszVector<BuilderPendingPayment> computeBuilderPendingPayments(
      final BeaconStateHeze pre, final Set<Bytes48> registeredBuilders) {
    final BuilderPendingPayment empty =
        schemaDefinitions.getBuilderPendingPaymentSchema().getDefault();
    final List<BuilderPendingPayment> payments = new ArrayList<>();
    for (final BuilderPendingPayment payment : pre.getBuilderPendingPayments()) {
      if (payment.getWithdrawal().getAmount().isZero()
          || isRegisteredBuilder(pre, payment, registeredBuilders)) {
        payments.add(payment);
      } else {
        payments.add(empty);
      }
    }
    return schemaDefinitions.getBuilderPendingPaymentsSchema().createFromElements(payments);
  }

  private static boolean isRegisteredBuilder(
      final BeaconStateHeze pre,
      final BuilderPendingPayment payment,
      final Set<Bytes48> registeredBuilders) {
    final BLSPublicKey pubkey =
        pre.getBuilders().get(payment.getWithdrawal().getBuilderIndex().intValue()).getPublicKey();
    return registeredBuilders.contains(pubkey.toBytesCompressed());
  }

  /** The proposers of the upgrade epoch and the next, drawn from the upgraded state. */
  private SszUInt64Vector computeProposerLookahead(
      final MutableBeaconStatePq state, final UInt64 epoch) {
    final List<UInt64> lookahead = new ArrayList<>();
    for (int i = 0; i <= config.getMinSeedLookahead(); i++) {
      beaconStateAccessors
          .getBeaconProposerIndices(state, epoch.plus(i))
          .forEach(index -> lookahead.add(UInt64.valueOf(index)));
    }
    return schemaDefinitions.getProposerLookaheadSchema().of(lookahead);
  }

  /**
   * The PTCs of the epoch before the upgrade keep their first PTC_SIZE_IZAR members; those of the
   * upgrade epoch and the next are drawn from the upgraded state.
   */
  private SszVector<SszUInt64Vector> computePtcWindow(
      final MutableBeaconStatePq state, final BeaconStateHeze pre, final UInt64 epoch) {
    final int slotsPerEpoch = config.getSlotsPerEpoch();
    final SszUInt64VectorSchema<?> ptcSchema =
        schemaDefinitions.getPtcWindowSchema().getPayloadTimelinessCommitteeSchema();
    final List<SszUInt64Vector> ptcWindow = new ArrayList<>();
    for (int offset = 0; offset < slotsPerEpoch; offset++) {
      ptcWindow.add(
          ptcSchema.of(
              pre.getPtcWindow().get(offset).asListUnboxed().subList(0, config.getPtcSizeIzar())));
    }
    final UInt64 startSlot = miscHelpers.computeStartSlotAtEpoch(epoch);
    final int size = schemaDefinitions.getPtcWindowSchema().getLength();
    for (int offset = slotsPerEpoch; offset < size; offset++) {
      ptcWindow.add(beaconStateAccessors.computePtc(state, startSlot.plus(offset - slotsPerEpoch)));
    }
    return schemaDefinitions.getPtcWindowSchema().createFromElements(ptcWindow);
  }
}
