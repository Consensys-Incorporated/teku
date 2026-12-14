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

package tech.pegasys.teku.validator.client.duties.payloadattestations;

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
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.FileBackedGraffitiProvider;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.client.ForkProvider;
import tech.pegasys.teku.validator.client.PqValidatorKeys;
import tech.pegasys.teku.validator.client.Validator;
import tech.pegasys.teku.validator.client.duties.DutyResult;
import tech.pegasys.teku.validator.client.duties.ValidatorDutyMetrics;
import tech.pegasys.teku.validator.client.duties.attestations.BatchAttestationSendingStrategy;
import tech.pegasys.teku.xmss.XmssSignature;

/** PQ validator.md, get_payload_attestation_message_signature: signed with the XMSS key. */
class PayloadAttestationProductionDutyPqTest {

  private static final String TYPE = "payload_attestation";
  private static final UInt64 SLOT = UInt64.valueOf(42);

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ForkInfo fork = dataStructureUtil.randomForkInfo();
  private final ForkProvider forkProvider = mock(ForkProvider.class);
  private final ValidatorApiChannel validatorApiChannel = mock(ValidatorApiChannel.class);
  private final ValidatorLogger validatorLogger = mock(ValidatorLogger.class);
  private final Signer blsSigner = mock(Signer.class);
  private final XmssSigner xmssSigner = mock(XmssSigner.class);
  private final PayloadAttestationData data = dataStructureUtil.randomPayloadAttestationData(SLOT);

  private final PayloadAttestationProductionDuty duty =
      new PayloadAttestationProductionDuty(
          spec,
          SLOT,
          forkProvider,
          validatorApiChannel,
          new BatchAttestationSendingStrategy<>(
              validatorApiChannel::sendPayloadAttestationMessages),
          ValidatorDutyMetrics.create(new StubMetricsSystem()));

  @BeforeEach
  void setUp() {
    when(forkProvider.getForkInfo(any())).thenReturn(completedFuture(fork));
    when(validatorApiChannel.createPayloadAttestationData(SLOT))
        .thenReturn(SafeFuture.completedFuture(Optional.of(data)));
    when(validatorApiChannel.sendPayloadAttestationMessages(any()))
        .thenReturn(SafeFuture.completedFuture(Collections.emptyList()));
  }

  @Test
  void sendsAPayloadAttestationMessageSignedWithXmss() {
    final XmssSignature signature = dataStructureUtil.randomXmssSignature();
    when(xmssSigner.signPayloadAttestationData(data, fork)).thenReturn(completedFuture(signature));
    duty.addValidator(
        createValidator(Optional.of(new PqValidatorKeys(xmssSigner, null))), UInt64.valueOf(23));

    performAndReportDuty();

    final PayloadAttestationMessage expected =
        SchemaDefinitionsGloas.required(spec.atSlot(SLOT).getSchemaDefinitions())
            .getPayloadAttestationMessageSchema()
            .create(UInt64.valueOf(23), data, signature);
    verify(validatorApiChannel).sendPayloadAttestationMessages(List.of(expected));
    assertThat(expected.getXmssSignature()).isEqualTo(signature);
    verify(validatorLogger)
        .dutyCompleted(TYPE, SLOT, 1, Set.of(data.getBeaconBlockRoot()), Optional.empty());
    verifyNoInteractions(blsSigner);
  }

  @Test
  void failsForAValidatorWithoutPqKeys() {
    final Validator validator = createValidator(Optional.empty());
    duty.addValidator(validator, UInt64.valueOf(23));

    performAndReportDuty();

    verify(validatorLogger)
        .dutyFailed(
            eq(TYPE),
            eq(SLOT),
            eq(Set.of(validator.getPublicKey().toAbbreviatedString())),
            any(IllegalStateException.class));
    verify(validatorApiChannel, never()).sendPayloadAttestationMessages(any());
    verifyNoInteractions(blsSigner);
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
