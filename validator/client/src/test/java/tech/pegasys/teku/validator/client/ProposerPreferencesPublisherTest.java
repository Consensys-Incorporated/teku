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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.SpecMilestone.EIP8483;
import static tech.pegasys.teku.spec.SpecMilestone.GLOAS;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestTemplate;
import org.mockito.ArgumentCaptor;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.ethereum.json.types.validator.ProposerDuties;
import tech.pegasys.teku.ethereum.json.types.validator.ProposerDuty;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.logging.ValidatorLogger;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedProposerPreferences;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafBeforeRecordStartException;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.SubmitDataError;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;

// The validator client signs with BLS: EIP-8483 is the latest milestone it can sign for until it
// signs with XMSS in PQ
@TestSpecContext(milestone = {GLOAS, EIP8483})
public class ProposerPreferencesPublisherTest {

  private final ValidatorApiChannel validatorApiChannel = mock(ValidatorApiChannel.class);
  private final ProposerConfigPropertiesProvider proposerConfigPropertiesProvider =
      mock(ProposerConfigPropertiesProvider.class);
  private final ForkProvider forkProvider = mock(ForkProvider.class);

  private Spec spec;
  private DataStructureUtil dataStructureUtil;
  private ProposerPreferencesPublisher publisher;
  private OwnedValidators ownedValidators;
  private Signer signer;
  private Validator validator;
  private BLSPublicKey publicKey;
  private Eth1Address feeRecipient;
  private UInt64 gasLimit;

  private void setUp(final SpecContext specContext) {
    setUp(specContext.getSpec(), specContext.getDataStructureUtil());
  }

  private void setUp(final Spec spec, final DataStructureUtil dataStructureUtil) {
    this.spec = spec;
    this.dataStructureUtil = dataStructureUtil;
    signer = mock(Signer.class);
    publicKey = dataStructureUtil.randomPublicKey();
    feeRecipient = dataStructureUtil.randomEth1Address();
    gasLimit = dataStructureUtil.randomUInt64();
    validator = new Validator(publicKey, signer, Optional::empty);

    ownedValidators = new OwnedValidators(Map.of(publicKey, validator));

    publisher =
        new ProposerPreferencesPublisher(
            ownedValidators,
            spec,
            validatorApiChannel,
            proposerConfigPropertiesProvider,
            forkProvider);

    when(proposerConfigPropertiesProvider.refresh()).thenReturn(SafeFuture.COMPLETE);
    when(proposerConfigPropertiesProvider.getFeeRecipient(publicKey))
        .thenReturn(Optional.of(feeRecipient));
    when(proposerConfigPropertiesProvider.getGasLimit(eq(publicKey), any())).thenReturn(gasLimit);
    when(forkProvider.getForkInfo(any()))
        .thenReturn(SafeFuture.completedFuture(dataStructureUtil.randomForkInfo()));
    when(signer.signProposerPreferences(any(), any()))
        .thenReturn(SafeFuture.completedFuture(dataStructureUtil.randomSignature()));
    when(validatorApiChannel.sendSignedProposerPreferences(anyList()))
        .thenReturn(SafeFuture.completedFuture(List.of()));
  }

  @TestTemplate
  void shouldPublishWhenDutiesIncludeOurValidator(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);

    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(publicKey, 42, slot)),
            false));

    verify(proposerConfigPropertiesProvider).refresh();
    verify(validatorApiChannel).sendSignedProposerPreferences(anyList());
    // duties may be for a future epoch, so the gas limit must be resolved for that epoch
    verify(proposerConfigPropertiesProvider).getGasLimit(publicKey, epoch);
  }

  @TestTemplate
  void shouldReceiveValidationRejectionDescription(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    final String rejectionDescription = "Invalid proposer preferences signature";
    when(validatorApiChannel.sendSignedProposerPreferences(anyList()))
        .thenReturn(
            SafeFuture.completedFuture(
                List.of(new SubmitDataError(UInt64.ZERO, rejectionDescription))));

    try (LogCaptor logCaptor = LogCaptor.forClass(ValidatorLogger.class)) {
      publisher.onProposerDutiesLoaded(
          epoch,
          new ProposerDuties(
              dataStructureUtil.randomBytes32(),
              List.of(new ProposerDuty(publicKey, 42, slot)),
              false));

      assertThat(logCaptor.getErrorLogs())
          .singleElement()
          .asString()
          .contains("Failed to publish proposer preferences for epoch " + epoch);
      assertThat(logCaptor.getErrorThrowables())
          .extracting(error -> error.getCause().getMessage())
          .containsExactly(rejectionDescription);
    }
  }

  @TestTemplate
  void shouldNotPublishWhenNoDutiesForOurValidators(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    final BLSPublicKey otherKey = dataStructureUtil.randomPublicKey();

    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(otherKey, 99, slot)),
            false));

    verify(validatorApiChannel, never()).sendSignedProposerPreferences(anyList());
  }

  @TestTemplate
  void shouldNotPublishWhenFeeRecipientNotConfigured(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);

    when(proposerConfigPropertiesProvider.getFeeRecipient(publicKey)).thenReturn(Optional.empty());

    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(publicKey, 42, slot)),
            false));

    verify(validatorApiChannel, never()).sendSignedProposerPreferences(anyList());
  }

  @TestTemplate
  void shouldPublishRemainingPreferencesWhenSigningFails(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);

    final int failingValidatorIndex = 99;
    final int successfulValidatorIndex = 42;

    final BLSPublicKey failingKey = dataStructureUtil.randomPublicKey();
    final Signer failingSigner = mock(Signer.class);
    final Validator failingValidator = new Validator(failingKey, failingSigner, Optional::empty);
    ownedValidators.addValidator(failingValidator);

    when(proposerConfigPropertiesProvider.getFeeRecipient(failingKey))
        .thenReturn(Optional.of(dataStructureUtil.randomEth1Address()));
    when(proposerConfigPropertiesProvider.getGasLimit(eq(failingKey), any())).thenReturn(gasLimit);
    when(failingSigner.signProposerPreferences(any(), any()))
        .thenReturn(SafeFuture.failedFuture(new UnsupportedOperationException("not supported")));

    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(
                new ProposerDuty(failingKey, failingValidatorIndex, slot),
                new ProposerDuty(publicKey, successfulValidatorIndex, slot.plus(1))),
            false));

    @SuppressWarnings("unchecked")
    final ArgumentCaptor<List<SignedProposerPreferences>> captor =
        ArgumentCaptor.forClass(List.class);
    verify(validatorApiChannel).sendSignedProposerPreferences(captor.capture());
    final List<SignedProposerPreferences> published = captor.getValue();
    assertThat(published).hasSize(1);
    assertThat(published.getFirst().getMessage().getValidatorIndex())
        .isEqualTo(UInt64.valueOf(successfulValidatorIndex));
  }

  @TestTemplate
  void shouldNotPublishForProposalSlotsThatHaveStarted(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch).plus(5);
    final BLSPublicKey otherKey = dataStructureUtil.randomPublicKey();
    ownedValidators.addValidator(new Validator(otherKey, signer, Optional::empty));
    when(proposerConfigPropertiesProvider.getFeeRecipient(otherKey))
        .thenReturn(Optional.of(feeRecipient));
    when(proposerConfigPropertiesProvider.getGasLimit(eq(otherKey), any())).thenReturn(gasLimit);

    publisher.onSlot(slot);
    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(
                new ProposerDuty(publicKey, 41, slot.minus(1)),
                new ProposerDuty(publicKey, 42, slot),
                new ProposerDuty(otherKey, 43, slot.plus(1))),
            false));

    assertThat(capturePublishedPreferences())
        .singleElement()
        .satisfies(
            preferences -> {
              assertThat(preferences.getMessage().getProposalSlot()).isEqualTo(slot.plus(1));
              assertThat(preferences.getMessage().getValidatorIndex())
                  .isEqualTo(UInt64.valueOf(43));
            });
  }

  @TestTemplate
  void shouldNotPublishWhenAllProposalSlotsHaveStarted(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 lastSlotOfEpoch = spec.computeStartSlotAtEpoch(epoch.increment()).minus(1);

    // the duties of an epoch which is ending, reloaded in its last slot
    publisher.onSlot(lastSlotOfEpoch);
    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(
                new ProposerDuty(publicKey, 42, spec.computeStartSlotAtEpoch(epoch)),
                new ProposerDuty(publicKey, 42, lastSlotOfEpoch)),
            false));

    verify(proposerConfigPropertiesProvider, never()).refresh();
    verify(signer, never()).signProposerPreferences(any(), any());
    verify(validatorApiChannel, never()).sendSignedProposerPreferences(anyList());
  }

  @TestTemplate
  void shouldNotSendPreferencesWhoseProposalSlotStartedWhileSigning(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    final SafeFuture<BLSSignature> signature = new SafeFuture<>();
    when(signer.signProposerPreferences(any(), any())).thenReturn(signature);

    publisher.onSlot(slot.minus(1));
    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(publicKey, 42, slot)),
            false));
    publisher.onSlot(slot);
    signature.complete(dataStructureUtil.randomSignature());

    verify(validatorApiChannel, never()).sendSignedProposerPreferences(anyList());
  }

  @TestTemplate
  void shouldNotRepublishPreferencesForTheSameDependentRoot(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    final ProposerDuties duties =
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(publicKey, 42, slot)),
            false);

    publisher.onProposerDutiesLoaded(epoch, duties);
    publisher.onProposerDutiesLoaded(epoch, duties);

    verify(signer).signProposerPreferences(any(), any());
    verify(validatorApiChannel).sendSignedProposerPreferences(anyList());
  }

  @TestTemplate
  void shouldRepublishPreferencesWhenDependentRootChanges(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    final Bytes32 firstRoot = dataStructureUtil.randomBytes32();
    final Bytes32 secondRoot = dataStructureUtil.randomBytes32();

    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(firstRoot, List.of(new ProposerDuty(publicKey, 42, slot)), false));
    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(secondRoot, List.of(new ProposerDuty(publicKey, 42, slot)), false));

    @SuppressWarnings("unchecked")
    final ArgumentCaptor<List<SignedProposerPreferences>> captor =
        ArgumentCaptor.forClass(List.class);
    verify(validatorApiChannel, times(2)).sendSignedProposerPreferences(captor.capture());
    assertThat(captor.getAllValues())
        .extracting(published -> published.getFirst().getMessage().getDependentRoot())
        .containsExactly(firstRoot, secondRoot);
  }

  @TestTemplate
  void shouldRepublishOnlyPreferencesTheBeaconNodeRejected(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    final ProposerDuties duties =
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(
                new ProposerDuty(publicKey, 42, slot),
                new ProposerDuty(publicKey, 42, slot.plus(1))),
            false);
    when(validatorApiChannel.sendSignedProposerPreferences(anyList()))
        .thenReturn(
            SafeFuture.completedFuture(List.of(new SubmitDataError(UInt64.ONE, "rejected"))))
        .thenReturn(SafeFuture.completedFuture(List.of()));

    publisher.onProposerDutiesLoaded(epoch, duties);
    publisher.onProposerDutiesLoaded(epoch, duties);

    @SuppressWarnings("unchecked")
    final ArgumentCaptor<List<SignedProposerPreferences>> captor =
        ArgumentCaptor.forClass(List.class);
    verify(validatorApiChannel, times(2)).sendSignedProposerPreferences(captor.capture());
    assertThat(captor.getAllValues().getFirst()).hasSize(2);
    assertThat(captor.getAllValues().getLast())
        .singleElement()
        .satisfies(
            preferences ->
                assertThat(preferences.getMessage().getProposalSlot()).isEqualTo(slot.plus(1)));
  }

  @TestTemplate
  void shouldNotSignAgainWhenDutiesAreReloadedWhileSigning(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    final SafeFuture<BLSSignature> signature = new SafeFuture<>();
    when(signer.signProposerPreferences(any(), any())).thenReturn(signature);
    final ProposerDuties duties =
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(publicKey, 42, slot)),
            false);

    publisher.onProposerDutiesLoaded(epoch, duties);
    publisher.onProposerDutiesLoaded(epoch, duties);
    signature.complete(dataStructureUtil.randomSignature());

    verify(signer).signProposerPreferences(any(), any());
    verify(validatorApiChannel).sendSignedProposerPreferences(anyList());
  }

  @TestTemplate
  void shouldRepublishPreferencesWhenSigningFailed(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    when(signer.signProposerPreferences(any(), any()))
        .thenReturn(SafeFuture.failedFuture(new IllegalStateException("signer unavailable")))
        .thenReturn(SafeFuture.completedFuture(dataStructureUtil.randomSignature()));
    final ProposerDuties duties =
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(publicKey, 42, slot)),
            false);

    publisher.onProposerDutiesLoaded(epoch, duties);
    verify(validatorApiChannel, never()).sendSignedProposerPreferences(anyList());

    publisher.onProposerDutiesLoaded(epoch, duties);
    verify(validatorApiChannel).sendSignedProposerPreferences(anyList());
  }

  @TestTemplate
  void shouldRepublishPreferencesAfterPossibleMissedEvents(final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    final ProposerDuties duties =
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(publicKey, 42, slot)),
            false);

    publisher.onProposerDutiesLoaded(epoch, duties);
    // e.g. the beacon node restarted, losing the preferences it held
    publisher.onPossibleMissedEvents();
    publisher.onProposerDutiesLoaded(epoch, duties);

    verify(validatorApiChannel, times(2)).sendSignedProposerPreferences(anyList());
  }

  @TestTemplate
  void shouldKeepLaterReservationWhenEarlierPublishFailsAfterPossibleMissedEvents(
      final SpecContext specContext) {
    setUp(specContext);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = spec.computeStartSlotAtEpoch(epoch);
    final SafeFuture<BLSSignature> firstSignature = new SafeFuture<>();
    when(signer.signProposerPreferences(any(), any()))
        .thenReturn(firstSignature)
        .thenReturn(SafeFuture.completedFuture(dataStructureUtil.randomSignature()));
    final ProposerDuties duties =
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(publicKey, 42, slot)),
            false);

    publisher.onProposerDutiesLoaded(epoch, duties);
    publisher.onPossibleMissedEvents();
    // published by the reload after the missed events, while the first is still signing
    publisher.onProposerDutiesLoaded(epoch, duties);
    firstSignature.completeExceptionally(new IllegalStateException("signer unavailable"));
    publisher.onProposerDutiesLoaded(epoch, duties);

    verify(signer, times(2)).signProposerPreferences(any(), any());
    verify(validatorApiChannel).sendSignedProposerPreferences(anyList());
  }

  private List<SignedProposerPreferences> capturePublishedPreferences() {
    @SuppressWarnings("unchecked")
    final ArgumentCaptor<List<SignedProposerPreferences>> captor =
        ArgumentCaptor.forClass(List.class);
    verify(validatorApiChannel).sendSignedProposerPreferences(captor.capture());
    return captor.getValue();
  }

  @Test
  void shouldSignPqPreferencesWithXmss() {
    final Spec pqSpec = TestSpecFactory.createMinimalPq();
    final DataStructureUtil pqData = new DataStructureUtil(pqSpec);
    setUp(pqSpec, pqData);
    final XmssSigner xmssSigner = mock(XmssSigner.class);
    final XmssPublicKey xmssPublicKey = XmssPublicKey.fromBytes(pqData.randomBytes32());
    when(xmssSigner.getPublicKey()).thenReturn(xmssPublicKey);
    final XmssSignature xmssSignature =
        XmssSignature.fromBytes(pqData.randomXmssSignature().getBytes());
    when(xmssSigner.signProposerPreferences(any(), any()))
        .thenReturn(SafeFuture.completedFuture(xmssSignature));
    final Validator pqValidator =
        new Validator(publicKey, signer, Optional::empty, false, Optional.of(xmssSigner));
    publisher =
        new ProposerPreferencesPublisher(
            new OwnedValidators(Map.of(publicKey, pqValidator)),
            pqSpec,
            validatorApiChannel,
            proposerConfigPropertiesProvider,
            forkProvider);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 slot = pqSpec.computeStartSlotAtEpoch(epoch);

    // From PQ, the duty names the validator by its XMSS key
    publisher.onProposerDutiesLoaded(
        epoch,
        new ProposerDuties(
            pqData.randomBytes32(),
            List.of(new ProposerDuty(xmssPublicKey.toBytes(), 42, slot)),
            false));

    @SuppressWarnings("unchecked")
    final ArgumentCaptor<List<SignedProposerPreferences>> captor =
        ArgumentCaptor.forClass(List.class);
    verify(validatorApiChannel).sendSignedProposerPreferences(captor.capture());
    final SignedProposerPreferences published = captor.getValue().getFirst();
    assertThat(published.isXmssSigned()).isTrue();
    assertThat(published.getXmssSignature()).isEqualTo(xmssSignature.toBytes());
    assertThat(published.getMessage().getProposalSlot()).isEqualTo(slot);
    verify(signer, never()).signProposerPreferences(any(), any());
  }

  @Test
  void shouldNotRetryPqPreferencesRefusedBeforeTheXmssLeafRecordStart() {
    final Spec pqSpec = TestSpecFactory.createMinimalPq();
    final DataStructureUtil pqData = new DataStructureUtil(pqSpec);
    setUp(pqSpec, pqData);
    final XmssSigner xmssSigner = mock(XmssSigner.class);
    final XmssPublicKey xmssPublicKey = XmssPublicKey.fromBytes(pqData.randomBytes32());
    when(xmssSigner.getPublicKey()).thenReturn(xmssPublicKey);
    final UInt64 epoch = UInt64.valueOf(6);
    final UInt64 refusedSlot = pqSpec.computeStartSlotAtEpoch(epoch);
    final UInt64 allowedSlot = refusedSlot.plus(1);
    final XmssSignature xmssSignature =
        XmssSignature.fromBytes(pqData.randomXmssSignature().getBytes());
    // As after the slashing protection directory was deleted: the new XMSS leaf record refuses
    // preferences an earlier record could have signed
    when(xmssSigner.signProposerPreferences(any(), any()))
        .thenAnswer(
            invocation -> {
              final ProposerPreferences preferences = invocation.getArgument(0);
              return preferences.getProposalSlot().equals(refusedSlot)
                  ? SafeFuture.failedFuture(
                      new XmssLeafBeforeRecordStartException(
                          "proposer preferences", xmssPublicKey, UInt64.valueOf(40_000)))
                  : SafeFuture.completedFuture(xmssSignature);
            });
    final Validator pqValidator =
        new Validator(publicKey, signer, Optional::empty, false, Optional.of(xmssSigner));
    publisher =
        new ProposerPreferencesPublisher(
            new OwnedValidators(Map.of(publicKey, pqValidator)),
            pqSpec,
            validatorApiChannel,
            proposerConfigPropertiesProvider,
            forkProvider);
    final ProposerDuties duties =
        new ProposerDuties(
            pqData.randomBytes32(),
            List.of(
                new ProposerDuty(xmssPublicKey.toBytes(), 42, refusedSlot),
                new ProposerDuty(xmssPublicKey.toBytes(), 42, allowedSlot)),
            false);

    publisher.onProposerDutiesLoaded(epoch, duties);

    assertThat(capturePublishedPreferences())
        .extracting(preferences -> preferences.getMessage().getProposalSlot())
        .containsExactly(allowedSlot);

    // The record's start never moves back, so a reload doesn't ask it again
    publisher.onProposerDutiesLoaded(epoch, duties);

    verify(xmssSigner, times(2)).signProposerPreferences(any(), any());
    verify(validatorApiChannel).sendSignedProposerPreferences(anyList());
  }

  @Test
  void shouldPublishFirstGloasEpochDutiesLoadedDuringLastFuluEpoch() {
    final Spec transitionSpec = TestSpecFactory.createMinimalWithGloasForkEpoch(UInt64.ONE);
    setUp(transitionSpec, new DataStructureUtil(transitionSpec));

    final UInt64 gloasEpoch = UInt64.ONE;
    final UInt64 firstGloasSlot = spec.computeStartSlotAtEpoch(gloasEpoch);
    assertThat(spec.areProposerAndBuilderPreferencesRequiredAtEpoch(UInt64.ZERO)).isFalse();

    publisher.onProposerDutiesLoaded(
        gloasEpoch,
        new ProposerDuties(
            dataStructureUtil.randomBytes32(),
            List.of(new ProposerDuty(publicKey, 42, firstGloasSlot)),
            false));

    verify(signer).signProposerPreferences(any(), any());
    verify(validatorApiChannel).sendSignedProposerPreferences(anyList());
  }
}
