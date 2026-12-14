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

package tech.pegasys.teku.validator.client.duties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFuture.completedFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.logging.ValidatorLogger;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsElectra;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.FileBackedGraffitiProvider;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.client.ForkProvider;
import tech.pegasys.teku.validator.client.PqValidatorKeys;
import tech.pegasys.teku.validator.client.Validator;
import tech.pegasys.teku.validator.client.duties.attestations.AttestationProductionDuty;
import tech.pegasys.teku.validator.client.duties.attestations.BatchAttestationSendingStrategy;
import tech.pegasys.teku.xmss.XmssSignature;

/** PQ validator.md, attesting: a SingleAttestation signed with the validator's XMSS key. */
class AttestationProductionDutyPqTest {

  private static final String TYPE = "attestation";
  private static final UInt64 SLOT = UInt64.valueOf(17);

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ForkInfo fork = dataStructureUtil.randomForkInfo();
  private final ForkProvider forkProvider = mock(ForkProvider.class);
  private final ValidatorApiChannel validatorApiChannel = mock(ValidatorApiChannel.class);
  private final ValidatorLogger validatorLogger = mock(ValidatorLogger.class);
  private final XmssSigner xmssSigner = mock(XmssSigner.class);
  private final Signer blsSigner = mock(Signer.class);

  private final AttestationProductionDuty duty =
      new AttestationProductionDuty(
          spec,
          SLOT,
          forkProvider,
          validatorApiChannel,
          new BatchAttestationSendingStrategy<>(validatorApiChannel::sendSignedAttestations),
          ValidatorDutyMetrics.create(new StubMetricsSystem()));

  private AttestationData attestationData;

  @BeforeEach
  void setUp() {
    final UInt64 epoch = spec.computeEpochAtSlot(SLOT);
    attestationData =
        new AttestationData(
            SLOT,
            UInt64.ZERO,
            dataStructureUtil.randomBytes32(),
            new Checkpoint(epoch.decrement(), dataStructureUtil.randomBytes32()),
            new Checkpoint(epoch, dataStructureUtil.randomBytes32()));
    when(forkProvider.getForkInfo(any())).thenReturn(completedFuture(fork));
    when(validatorApiChannel.createAttestationData(SLOT, 0))
        .thenReturn(completedFuture(Optional.of(attestationData)));
    when(validatorApiChannel.sendSignedAttestations(any()))
        .thenReturn(SafeFuture.completedFuture(Collections.emptyList()));
  }

  @Test
  void sendsASingleAttestationSignedWithXmss() {
    final XmssSignature signature = dataStructureUtil.randomXmssSignature();
    when(xmssSigner.signAttestationData(attestationData, fork))
        .thenReturn(completedFuture(signature));
    final Validator validator = createValidator(Optional.of(new PqValidatorKeys(xmssSigner, null)));

    final SafeFuture<Optional<AttestationData>> data = duty.addValidator(validator, 2, 5, 10, 11);
    performAndReportDuty();

    final SingleAttestation expected =
        SchemaDefinitionsElectra.required(spec.atSlot(SLOT).getSchemaDefinitions())
            .getSingleAttestationSchema()
            .create(UInt64.valueOf(2), UInt64.valueOf(10), attestationData, signature);
    assertThat(data).isCompletedWithValue(Optional.of(attestationData));
    verify(validatorApiChannel).sendSignedAttestations(List.of(expected));
    assertThat(expected.isXmssSigned()).isTrue();
    verifyNoInteractions(blsSigner);
    verify(validatorLogger, never()).dutyFailed(any(), any(), any(), any());
  }

  @Test
  void failsForAValidatorWithoutPqKeys() {
    final Validator validator = createValidator(Optional.empty());

    final SafeFuture<Optional<AttestationData>> data = duty.addValidator(validator, 0, 5, 10, 11);
    performAndReportDuty();

    assertThat(data).isCompletedWithValue(Optional.of(attestationData));
    verify(validatorLogger)
        .dutyFailed(
            eq(TYPE),
            eq(SLOT),
            eq(Set.of(validator.getPublicKey().toAbbreviatedString())),
            any(IllegalStateException.class));
    verifyNoInteractions(blsSigner);
    verify(validatorApiChannel, never()).sendSignedAttestations(any());
  }

  private Validator createValidator(final Optional<PqValidatorKeys> pqKeys) {
    return new Validator(
        dataStructureUtil.randomPublicKey(),
        blsSigner,
        new FileBackedGraffitiProvider(),
        true,
        pqKeys);
  }

  private void performAndReportDuty() {
    final SafeFuture<DutyResult> result = duty.performDuty();
    assertThat(result).isCompleted();
    safeJoin(result).report(TYPE, SLOT, validatorLogger);
  }
}
