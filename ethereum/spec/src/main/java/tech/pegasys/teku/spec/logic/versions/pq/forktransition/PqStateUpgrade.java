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

import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_DEPOSIT_PREFIX;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_PUBKEY_SIZE;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.Comparator;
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
import tech.pegasys.teku.infrastructure.ssz.collections.SszMutableUInt64List;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64Vector;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszUInt64VectorSchema;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateCache;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.MutableBeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingConsolidation;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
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
 * upgrade_to_izar, with the attesting sets of EIP-8558. The Heze state is read with Heze's helpers:
 * Izar's take the active validators from the attesting sets and the maximum effective balance from
 * the validator.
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
    final UInt64 epoch = hezeBeaconStateAccessors.getCurrentEpoch(preState);
    final MutableBeaconStateHeze pre = BeaconStateHeze.required(preState).createWritableCopy();

    removeUnfinalizedPqRegistrations(pre);
    final List<XmssPublicKey> legacyPubkeys =
        pre.getValidators().stream()
            .map(validator -> MiscHelpersPq.computeLegacyXmssPubkey(validator.getPubkeyBytes()))
            .toList();
    final Map<Integer, ValidatorPqRegistration> registrations =
        getValidatorPqRegistrations(pre, new HashSet<>(legacyPubkeys));
    final Map<Integer, UInt64> sweepThresholds =
        processValidatorPqRegistrations(pre, epoch, registrations);
    final List<Validator> validators =
        computeValidators(pre, epoch, registrations, sweepThresholds, legacyPubkeys);
    final Set<Bytes48> registeredBuilders = getBuilderPqRegistrations(pre).keySet();
    // The consolidations changed the effective balances that the quorum is drawn from
    BeaconStateCache.getTransitionCaches(pre).getTotalActiveBalance().invalidate(epoch);
    final UInt64 quorum = hezeBeaconStateAccessors.getBuilderPaymentQuorumThreshold(pre);

    final BeaconStatePq post =
        BeaconStatePq.required(schemaDefinitions.getBeaconStateSchema().createEmpty())
            .updatedPq(
                state -> {
                  state.setGenesisTime(pre.getGenesisTime());
                  state.setGenesisValidatorsRoot(pre.getGenesisValidatorsRoot());
                  state.setSlot(pre.getSlot());
                  state.setFork(
                      new Fork(
                          pre.getFork().getCurrentVersion(), config.getIzarForkVersion(), epoch));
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
                  state.setPendingDeposits(computePendingDeposits(pre, validators));
                  state.setPendingPartialWithdrawals(pre.getPendingPartialWithdrawals());
                  state.setPendingConsolidations(pre.getPendingConsolidations());
                  state.setBuilders(computeBuilders(pre, epoch, registeredBuilders));
                  state.setNextWithdrawalBuilderIndex(pre.getNextWithdrawalBuilderIndex());
                  state.setExecutionPayloadAvailability(pre.getExecutionPayloadAvailability());
                  state.setBuilderPendingPayments(
                      computeBuilderPendingPayments(pre, registeredBuilders));
                  state.setBuilderPendingWithdrawals(
                      computeBuilderPendingWithdrawals(pre, registeredBuilders, quorum));
                  state.setLatestExecutionPayloadBid(pre.getLatestExecutionPayloadBid());
                  state.setPayloadExpectedWithdrawals(pre.getPayloadExpectedWithdrawals());

                  attestingSets.initializeAttestingSets(state);
                  state.setProposerLookahead(computeProposerLookahead(state, epoch));
                  state.setPtcWindow(computePtcWindow(state, pre, epoch));
                });
    return post;
  }

  /**
   * remove_unfinalized_pq_registrations: drop every registration last written after the finalized
   * slot.
   */
  private void removeUnfinalizedPqRegistrations(final MutableBeaconStateHeze pre) {
    final UInt64 finalizedSlot =
        hezeMiscHelpers.computeStartSlotAtEpoch(pre.getFinalizedCheckpoint().getEpoch());
    pre.setValidatorPqRegistrations(
        pre.getValidatorPqRegistrations().stream()
            .filter(registration -> registration.getSlot().isLessThanOrEqualTo(finalizedSlot))
            .collect(pre.getValidatorPqRegistrations().getSchema().collector()));
    pre.setBuilderPqRegistrations(
        pre.getBuilderPqRegistrations().stream()
            .filter(registration -> registration.getSlot().isLessThanOrEqualTo(finalizedSlot))
            .collect(pre.getBuilderPqRegistrations().getSchema().collector()));
  }

  /**
   * get_validator_pq_registrations: the registrations of validators for themselves, by validator
   * index, except those of a key derived from a validator's BLS key.
   */
  private static Map<Integer, ValidatorPqRegistration> getValidatorPqRegistrations(
      final BeaconStateHeze pre, final Set<XmssPublicKey> legacyPubkeys) {
    final Map<Integer, ValidatorPqRegistration> registrations = new HashMap<>();
    for (final ValidatorPqRegistration registration : pre.getValidatorPqRegistrations()) {
      if (registration.isSelfRegistration()
          && !legacyPubkeys.contains(registrationXmssPubkey(registration))) {
        registrations.put(registration.getValidatorIndex().intValue(), registration);
      }
    }
    return registrations;
  }

  /**
   * get_builder_pq_registrations: the builder registrations, by builder key, except those of a key
   * derived from a builder's BLS key.
   */
  private static Map<Bytes48, BuilderPqRegistration> getBuilderPqRegistrations(
      final BeaconStateHeze pre) {
    final Set<XmssPublicKey> legacyPubkeys = new HashSet<>();
    for (final Builder builder : pre.getBuilders()) {
      legacyPubkeys.add(
          MiscHelpersPq.computeLegacyXmssPubkey(builder.getPublicKey().toBytesCompressed()));
    }
    final Map<Bytes48, BuilderPqRegistration> registrations = new HashMap<>();
    for (final BuilderPqRegistration registration : pre.getBuilderPqRegistrations()) {
      if (!legacyPubkeys.contains(XmssPublicKey.fromBytes(registration.getPqData()))) {
        registrations.put(registration.getBuilderPubkey().toBytesCompressed(), registration);
      }
    }
    return registrations;
  }

  /**
   * process_validator_pq_registrations: fix the sweep threshold of each registered validator, then
   * consolidate into it up to that threshold. Returns the thresholds.
   */
  private Map<Integer, UInt64> processValidatorPqRegistrations(
      final MutableBeaconStateHeze pre,
      final UInt64 epoch,
      final Map<Integer, ValidatorPqRegistration> registrations) {
    final Map<Integer, UInt64> sweepThresholds = new HashMap<>();
    registrations.forEach(
        (index, registration) ->
            sweepThresholds.put(index, getUpgradeSweepThreshold(pre, registration)));

    final SszMutableUInt64List balances = pre.getBalances();
    final IntSet sources = new IntOpenHashSet();
    final IntSet targets = new IntOpenHashSet();
    for (final Consolidation consolidation : getConsolidationTargets(pre, epoch, registrations)) {
      final int source = consolidation.source();
      final int target = consolidation.target();
      sources.add(source);
      final UInt64 sweepThreshold = sweepThresholds.get(target);
      final UInt64 targetBalance = balances.getElement(target);
      if (targetBalance.isGreaterThanOrEqualTo(sweepThreshold)) {
        continue;
      }
      final UInt64 amount = balances.getElement(source).min(sweepThreshold.minus(targetBalance));
      applyUpgradeConsolidation(pre, source, target, amount);
      targets.add(target);
    }

    pre.setPendingConsolidations(
        pre.getPendingConsolidations().stream()
            .filter(consolidation -> !sources.contains(consolidation.getSourceIndex()))
            .collect(pre.getPendingConsolidations().getSchema().collector()));

    // A target counts its consolidated balance at once
    targets
        .intStream()
        .sorted()
        .forEach(
            target ->
                pre.getValidators()
                    .update(
                        target,
                        validator ->
                            validator.withEffectiveBalance(
                                flooredBalance(balances.getElement(target)))));
    return sweepThresholds;
  }

  private record Consolidation(int source, int target) {}

  /**
   * get_consolidation_targets: the consolidations into a registered validator. Those via PQ
   * registration whose source has activated come first, by slot and then source index, then the
   * pending consolidations whose source is not slashed, in queue order.
   */
  private static List<Consolidation> getConsolidationTargets(
      final BeaconStateHeze pre,
      final UInt64 epoch,
      final Map<Integer, ValidatorPqRegistration> registrations) {
    final SszList<Validator> validators = pre.getValidators();
    final List<Consolidation> consolidations = new ArrayList<>();
    pre.getValidatorPqRegistrations().stream()
        .sorted(
            Comparator.comparing(ValidatorPqRegistration::getSlot)
                .thenComparing(ValidatorPqRegistration::getValidatorIndex))
        .forEach(
            registration -> {
              final int source = registration.getValidatorIndex().intValue();
              final int target = registration.getTargetIndex().intValue();
              if (source != target
                  && registrations.containsKey(target)
                  && validators.get(source).getActivationEpoch().isLessThanOrEqualTo(epoch)) {
                consolidations.add(new Consolidation(source, target));
              }
            });
    for (final PendingConsolidation pendingConsolidation : pre.getPendingConsolidations()) {
      final int source = pendingConsolidation.getSourceIndex();
      final int target = pendingConsolidation.getTargetIndex();
      if (!validators.get(source).isSlashed() && registrations.containsKey(target)) {
        consolidations.add(new Consolidation(source, target));
      }
    }
    return consolidations;
  }

  /** apply_upgrade_consolidation: move {@code amount} of the source's balance into the target. */
  private void applyUpgradeConsolidation(
      final MutableBeaconStateHeze pre, final int source, final int target, final UInt64 amount) {
    final SszMutableUInt64List balances = pre.getBalances();
    balances.setElement(target, balances.getElement(target).plus(amount));
    balances.setElement(source, balances.getElement(source).minusMinZero(amount));
    final UInt64 flooredBalance = flooredBalance(balances.getElement(source));
    pre.getValidators()
        .update(
            source,
            validator ->
                validator.withEffectiveBalance(
                    validator.getEffectiveBalance().min(flooredBalance)));
  }

  private UInt64 flooredBalance(final UInt64 balance) {
    return balance.minus(balance.mod(config.getEffectiveBalanceIncrement()));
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
   * compute_validators: a registered validator takes its keys from its registration and its maximum
   * effective balance from its sweep threshold; any other gets keys derived from its BLS key and is
   * exited.
   */
  private List<Validator> computeValidators(
      final BeaconStateHeze pre,
      final UInt64 epoch,
      final Map<Integer, ValidatorPqRegistration> registrations,
      final Map<Integer, UInt64> sweepThresholds,
      final List<XmssPublicKey> legacyPubkeys) {
    final UInt64 withdrawableEpoch =
        epoch.plus(config.getUnregisteredValidatorWithdrawabilityDelay());
    final SszList<Validator> preValidators = pre.getValidators();
    final List<Validator> validators = new ArrayList<>(preValidators.size());
    for (int index = 0; index < preValidators.size(); index++) {
      final Validator validator = preValidators.get(index);
      final ValidatorPqRegistration registration = registrations.get(index);
      final Eth1Address executionAddress =
          hezePredicates.hasExecutionWithdrawalCredential(validator)
              ? Eth1Address.fromBytes(validator.getWithdrawalCredentials().slice(12))
              : Eth1Address.ZERO;
      if (registration != null) {
        validators.add(
            new ValidatorPq(
                0,
                registrationXmssPubkey(registration),
                registration.getPqData().slice(XMSS_PUBKEY_SIZE),
                executionAddress,
                sweepThresholds.get(index),
                validator.getEffectiveBalance(),
                validator.isSlashed(),
                validator.getActivationEligibilityEpoch(),
                validator.getActivationEpoch(),
                validator.getExitEpoch(),
                validator.getWithdrawableEpoch()));
      } else {
        validators.add(
            new ValidatorPq(
                0,
                legacyPubkeys.get(index),
                MiscHelpersPq.computeLegacyVrfRoot(validator.getPubkeyBytes()),
                executionAddress,
                hezeMiscHelpers.getMaxEffectiveBalance(validator),
                validator.getEffectiveBalance(),
                validator.isSlashed(),
                validator.getActivationEligibilityEpoch(),
                validator.getActivationEpoch(),
                validator.getExitEpoch().min(epoch),
                // A slashed validator keeps its withdrawable epoch for process_slashings
                validator.isSlashed()
                    ? validator.getWithdrawableEpoch()
                    : validator.getWithdrawableEpoch().min(withdrawableEpoch)));
      }
    }
    return validators;
  }

  /**
   * compute_builders: a registered builder takes its key from its registration; any other gets a
   * key derived from its BLS key and is exited.
   */
  private SszList<Builder> computeBuilders(
      final BeaconStateHeze pre, final UInt64 epoch, final Set<Bytes48> registeredBuilders) {
    final Map<Bytes48, BuilderPqRegistration> registrations = getBuilderPqRegistrations(pre);
    final List<Builder> builders = new ArrayList<>(pre.getBuilders().size());
    for (final Builder builder : pre.getBuilders()) {
      final Bytes48 pubkey = builder.getPublicKey().toBytesCompressed();
      final boolean registered = registeredBuilders.contains(pubkey);
      builders.add(
          new BuilderPq(
              registered
                  ? XmssPublicKey.fromBytes(registrations.get(pubkey).getPqData())
                  : MiscHelpersPq.computeLegacyXmssPubkey(pubkey),
              builder.getVersion(),
              builder.getExecutionAddress(),
              builder.getBalance(),
              builder.getDepositEpoch(),
              registered
                  ? builder.getWithdrawableEpoch()
                  : builder.getWithdrawableEpoch().min(epoch)));
    }
    return BeaconStateSchemaPq.required(schemaDefinitions.getBeaconStateSchema())
        .getBuildersSchema()
        .createFromElements(builders);
  }

  /**
   * compute_pending_deposits: a deposit for an existing validator names its XMSS key, one naming a
   * new legacy key is kept, and one naming an XMSS key is removed.
   */
  private SszList<PendingDeposit> computePendingDeposits(
      final BeaconStateHeze pre, final List<Validator> validators) {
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

  private static XmssPublicKey registrationXmssPubkey(final ValidatorPqRegistration registration) {
    return XmssPublicKey.fromBytes(registration.getPqData().slice(0, XMSS_PUBKEY_SIZE));
  }
}
