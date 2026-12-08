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

package tech.pegasys.teku.validator.client;

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.infrastructure.logging.ValidatorLogger.VALIDATOR_LOGGER;

import com.google.common.base.Throwables;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.ethereum.json.types.validator.ProposerDuty;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferencesSchema;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignature;
import tech.pegasys.teku.spec.logic.common.util.ProposerPreferencesUtil;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafBeforeRecordStartException;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.validator.api.SubmitDataError;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;

public class ProposerPreferencesPublisher extends AbstractPreferencesPublisher {

  private static final Logger LOG = LogManager.getLogger();

  private final ValidatorApiChannel validatorApiChannel;
  private final ForkProvider forkProvider;

  /**
   * Preferences the beacon node accepted, or that are being published, until their proposal slot
   * starts.
   */
  private final Map<PublishedPreferences, PublishAttempt> publishedPreferences =
      new ConcurrentHashMap<>();

  public ProposerPreferencesPublisher(
      final OwnedValidators ownedValidators,
      final Spec spec,
      final ValidatorApiChannel validatorApiChannel,
      final ProposerConfigPropertiesProvider proposerConfigPropertiesProvider,
      final ForkProvider forkProvider) {
    super(ownedValidators, spec, proposerConfigPropertiesProvider);
    this.validatorApiChannel = validatorApiChannel;
    this.forkProvider = forkProvider;
  }

  @Override
  SafeFuture<Void> publishPreferences(
      final UInt64 epoch,
      final List<ProposerDuty> ownedProposerDuties,
      final Bytes32 dependentRoot) {
    final int minSeedLookahead = spec.getGenesisSpec().getConfig().getMinSeedLookahead();
    checkArgument(
        minSeedLookahead == 1,
        "Proposer preferences can reuse the proposer duties dependent root only when "
            + "MIN_SEED_LOOKAHEAD is 1, but it is %s",
        minSeedLookahead);

    // Duties are reloaded whenever the beacon node reports a dependent root they do not expect,
    // often to the same dependent root. Gossip accepts preferences once per proposal slot and
    // dependent root, so those already published, or being published by an overlapping reload,
    // need not be signed and sent again. Reserving them here, before signing, stops overlapping
    // reloads both signing them; any the beacon node does not accept are released below
    publishedPreferences.keySet().removeIf(published -> hasStarted(published.proposalSlot()));
    final PublishAttempt attempt = new PublishAttempt();
    final List<ProposerDuty> unpublishedDuties =
        ownedProposerDuties.stream()
            .filter(
                duty ->
                    publishedPreferences.putIfAbsent(
                            new PublishedPreferences(duty.getSlot(), dependentRoot), attempt)
                        == null)
            .toList();
    if (unpublishedDuties.isEmpty()) {
      LOG.debug("Proposer preferences for epoch {} are already published", epoch);
      return SafeFuture.COMPLETE;
    }

    final ProposerPreferencesUtil preferencesUtil = spec.getProposerPreferencesUtil(epoch);
    final Set<PublishedPreferences> accepted = ConcurrentHashMap.newKeySet();
    // Preferences the XMSS leaf record refuses because a previous record could have signed them.
    // Refused for good, as a record's start limits never fall, so they stay reserved
    final Set<PublishedPreferences> refusedBeforeRecordStart = ConcurrentHashMap.newKeySet();
    final Set<String> validatorsRefusedBeforeRecordStart = ConcurrentHashMap.newKeySet();

    return forkProvider
        .getForkInfo(unpublishedDuties.getFirst().getSlot())
        .thenCompose(
            forkInfo ->
                SafeFuture.collectAll(
                    unpublishedDuties.stream()
                        .map(
                            duty ->
                                createSignedProposerPreferences(
                                    duty,
                                    epoch,
                                    dependentRoot,
                                    forkInfo,
                                    preferencesUtil,
                                    refusedBeforeRecordStart,
                                    validatorsRefusedBeforeRecordStart))))
        .thenPeek(
            __ -> {
              if (!validatorsRefusedBeforeRecordStart.isEmpty()) {
                VALIDATOR_LOGGER.proposerPreferencesSkippedBeforeLeafRecordStart(
                    epoch, validatorsRefusedBeforeRecordStart);
              }
            })
        .thenCompose(
            signedPreferences ->
                sendPreferences(
                    signedPreferences.stream()
                        .flatMap(Optional::stream)
                        // signing can take long enough for a proposal slot to start
                        .filter(
                            preferences -> !hasStarted(preferences.getMessage().getProposalSlot()))
                        .toList(),
                    accepted))
        .alwaysRun(
            () ->
                unpublishedDuties.stream()
                    .map(duty -> new PublishedPreferences(duty.getSlot(), dependentRoot))
                    .filter(
                        reserved ->
                            !accepted.contains(reserved)
                                && !refusedBeforeRecordStart.contains(reserved))
                    // only this attempt's reservations: after onPossibleMissedEvents a later reload
                    // may have reserved the same preferences again
                    .forEach(reserved -> publishedPreferences.remove(reserved, attempt)));
  }

  @Override
  public void onPossibleMissedEvents() {
    // The beacon node may have restarted, losing the preferences it held, or the validator client
    // may have failed over to another beacon node, so publish them again when duties are reloaded
    publishedPreferences.clear();
  }

  private SafeFuture<Void> sendPreferences(
      final List<SignedProposerPreferences> preferencesList,
      final Set<PublishedPreferences> accepted) {
    if (preferencesList.isEmpty()) {
      return SafeFuture.COMPLETE;
    }
    LOG.debug("Publishing {} proposer preferences", preferencesList.size());
    return validatorApiChannel
        .sendSignedProposerPreferences(preferencesList)
        .thenAccept(
            errors -> {
              final Set<Integer> rejectedIndices =
                  errors.stream()
                      .map(error -> error.index().intValue())
                      .collect(Collectors.toSet());
              for (int i = 0; i < preferencesList.size(); i++) {
                if (!rejectedIndices.contains(i)) {
                  final ProposerPreferences preferences = preferencesList.get(i).getMessage();
                  accepted.add(
                      new PublishedPreferences(
                          preferences.getProposalSlot(), preferences.getDependentRoot()));
                }
              }
              if (!errors.isEmpty()) {
                throw new IllegalArgumentException(
                    errors.stream()
                        .map(SubmitDataError::message)
                        .collect(Collectors.joining("; ")));
              }
              LOG.debug("{} proposer preferences published successfully", preferencesList.size());
            });
  }

  @Override
  void handlePublicationError(final UInt64 epoch, final Throwable error) {
    VALIDATOR_LOGGER.proposerPreferencesPublicationFailed(epoch, error);
  }

  private SafeFuture<Optional<SignedProposerPreferences>> createSignedProposerPreferences(
      final ProposerDuty duty,
      final UInt64 epoch,
      final Bytes32 dependentRoot,
      final ForkInfo forkInfo,
      final ProposerPreferencesUtil preferencesUtil,
      final Set<PublishedPreferences> refusedBeforeRecordStart,
      final Set<String> validatorsRefusedBeforeRecordStart) {
    // From PQ, the duty names the validator by its XMSS key; its config is keyed by its BLS key
    final Optional<Validator> validator =
        ownedValidators.getValidatorBySigningKey(duty.getPublicKeyBytes());
    if (validator.isEmpty()) {
      return SafeFuture.completedFuture(Optional.empty());
    }
    final BLSPublicKey publicKey = validator.get().getPublicKey();
    final Optional<Eth1Address> maybeFeeRecipient =
        proposerConfigPropertiesProvider.getFeeRecipient(publicKey);
    if (maybeFeeRecipient.isEmpty()) {
      return SafeFuture.completedFuture(Optional.empty());
    }

    // duties are loaded ahead of time, so the gas limit must be the one scheduled for the duty
    // epoch
    final UInt64 targetGasLimit = proposerConfigPropertiesProvider.getGasLimit(publicKey, epoch);
    final Optional<ProposerPreferences> maybePreferences =
        preferencesUtil.createProposerPreferences(
            dependentRoot,
            duty.getSlot(),
            UInt64.valueOf(duty.getValidatorIndex()),
            maybeFeeRecipient.get(),
            targetGasLimit);
    if (maybePreferences.isEmpty()) {
      // Pre-Gloas, the util is NOOP, nothing to publish
      return SafeFuture.completedFuture(Optional.empty());
    }
    final ProposerPreferences preferences = maybePreferences.get();

    return signProposerPreferences(
            validator.get(), duty.getSlot(), preferences, forkInfo, preferencesUtil)
        .exceptionally(
            error -> {
              if (Throwables.getRootCause(error) instanceof XmssLeafBeforeRecordStartException) {
                LOG.debug("Proposer preferences refused by the XMSS leaf record", error);
                refusedBeforeRecordStart.add(
                    new PublishedPreferences(duty.getSlot(), dependentRoot));
                validatorsRefusedBeforeRecordStart.add(publicKey.toAbbreviatedString());
              } else {
                LOG.warn("Failed to sign proposer preferences for validator {}", publicKey, error);
              }
              return Optional.empty();
            });
  }

  private SafeFuture<Optional<SignedProposerPreferences>> signProposerPreferences(
      final Validator validator,
      final UInt64 proposalSlot,
      final ProposerPreferences preferences,
      final ForkInfo forkInfo,
      final ProposerPreferencesUtil preferencesUtil) {
    if (spec.atSlot(proposalSlot).getMilestone().isLessThan(SpecMilestone.PQ)) {
      return validator
          .getSigner()
          .signProposerPreferences(preferences, forkInfo)
          .thenApply(
              signature -> preferencesUtil.createSignedProposerPreferences(preferences, signature));
    }
    // PQ: signed with leanXMSS at the preferences leaf of the proposal slot
    final Optional<XmssSigner> xmssSigner = validator.getXmssSigner();
    if (xmssSigner.isEmpty()) {
      return SafeFuture.failedFuture(
          new IllegalStateException("Validator has no PQ keys to sign proposer preferences"));
    }
    final SignedProposerPreferencesSchema schema =
        SchemaDefinitionsGloas.required(spec.atSlot(proposalSlot).getSchemaDefinitions())
            .getSignedProposerPreferencesSchema();
    return xmssSigner
        .get()
        .signProposerPreferences(preferences, forkInfo)
        .thenApply(
            signature ->
                Optional.of(schema.create(preferences, new SszXmssSignature(signature.toBytes()))));
  }

  private record PublishedPreferences(UInt64 proposalSlot, Bytes32 dependentRoot) {}

  /** Identifies the publish that reserved preferences, by identity. */
  private static final class PublishAttempt {}
}
