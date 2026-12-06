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

package tech.pegasys.teku.validator.client.duties.execution;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.logging.ValidatorLogger;
import tech.pegasys.teku.kzg.KZGProof;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.Blob;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelopeContents;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.datastructures.validator.BroadcastValidationLevel;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.FileBackedGraffitiProvider;
import tech.pegasys.teku.validator.api.PublishSignedExecutionPayloadResult;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.client.Validator;

class ExecutionPayloadDutyTest {

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  private final Signer signer = mock(Signer.class);
  private final ValidatorApiChannel validatorApiChannel = mock(ValidatorApiChannel.class);
  private final ValidatorLogger validatorLogger = mock(ValidatorLogger.class);

  private final Validator validator =
      new Validator(
          dataStructureUtil.randomPublicKey(),
          signer,
          new FileBackedGraffitiProvider(
              Optional.of(dataStructureUtil.randomBytes32()), Optional.empty()));
  private final ForkInfo fork = dataStructureUtil.randomForkInfo();

  private final StubAsyncRunner asyncRunner = new StubAsyncRunner();

  private ExecutionPayloadDuty duty;

  @BeforeEach
  public void setUp() {
    duty = new ExecutionPayloadDuty(spec, asyncRunner, validatorApiChannel, validatorLogger);
  }

  @Test
  public void performsDuty_onSelfBuiltBidIncludedInBlock() {
    final ExecutionPayloadBid bid = dataStructureUtil.randomExecutionPayloadBid();
    final Bytes32 beaconBlockRoot = dataStructureUtil.randomBytes32();

    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        dataStructureUtil.randomSignedExecutionPayloadEnvelope(42);

    when(validatorApiChannel.createUnsignedExecutionPayload(bid.getSlot(), beaconBlockRoot))
        .thenReturn(SafeFuture.completedFuture(Optional.of(signedExecutionPayload.getMessage())));
    when(signer.signExecutionPayloadEnvelope(signedExecutionPayload.getMessage(), fork))
        .thenReturn(SafeFuture.completedFuture(signedExecutionPayload.getSignature()));
    when(validatorApiChannel.publishSignedExecutionPayload(
            any(SignedExecutionPayloadEnvelope.class), any()))
        .thenReturn(
            SafeFuture.completedFuture(
                PublishSignedExecutionPayloadResult.success(
                    signedExecutionPayload.getBeaconBlockRoot())));

    duty.onSelfBuiltBidIncludedInBlock(validator, fork, bid, beaconBlockRoot);

    // should execute now
    asyncRunner.executeDueActions();

    verify(validatorApiChannel)
        .publishSignedExecutionPayload(
            signedExecutionPayload, Optional.of(BroadcastValidationLevel.GOSSIP));
    verify(validatorLogger)
        .logExecutionPayloadDuty(
            eq(signedExecutionPayload.getMessage().getSlot()),
            eq(signedExecutionPayload.getMessage().getBuilderIndex()),
            eq(signedExecutionPayload.getBeaconBlockRoot()),
            any());
  }

  @Test
  public void dutyFailureLogsAnError() {
    final ExecutionPayloadBid bid = dataStructureUtil.randomExecutionPayloadBid();
    final Bytes32 beaconBlockRoot = dataStructureUtil.randomBytes32();

    final IllegalStateException exception = new IllegalStateException("oopsy");
    when(validatorApiChannel.createUnsignedExecutionPayload(bid.getSlot(), beaconBlockRoot))
        .thenReturn(SafeFuture.failedFuture(exception));

    duty.onSelfBuiltBidIncludedInBlock(validator, fork, bid, beaconBlockRoot);
    asyncRunner.executeDueActions();

    verify(validatorLogger)
        .executionPayloadDutyFailed(
            eq(bid.getSlot()),
            eq(bid.getBuilderIndex()),
            argThat(throwable -> throwable.getCause().equals(exception)));
  }

  @Test
  public void publishesExecutionPayloadReturnedWithBlockAlongWithItsBlobs() {
    final SignedExecutionPayloadEnvelope signedExecutionPayload =
        dataStructureUtil.randomSignedExecutionPayloadEnvelope(42);
    final ExecutionPayloadEnvelope executionPayload = signedExecutionPayload.getMessage();
    final List<KZGProof> kzgProofs = dataStructureUtil.randomKZGProofs(2);
    final List<Blob> blobs = dataStructureUtil.randomBlobs(2, executionPayload.getSlot());

    when(signer.signExecutionPayloadEnvelope(executionPayload, fork))
        .thenReturn(SafeFuture.completedFuture(signedExecutionPayload.getSignature()));
    when(validatorApiChannel.publishSignedExecutionPayload(
            any(SignedExecutionPayloadEnvelopeContents.class), any()))
        .thenReturn(
            SafeFuture.completedFuture(
                PublishSignedExecutionPayloadResult.success(
                    signedExecutionPayload.getBeaconBlockRoot())));

    duty.onSelfBuiltPayloadIncludedWithBlock(validator, fork, executionPayload, kzgProofs, blobs);
    asyncRunner.executeDueActions();

    final SignedExecutionPayloadEnvelopeContents expectedContents =
        SchemaDefinitionsGloas.required(
                spec.atSlot(executionPayload.getSlot()).getSchemaDefinitions())
            .getSignedExecutionPayloadEnvelopeContentsSchema()
            .create(signedExecutionPayload, kzgProofs, blobs);
    verify(validatorApiChannel)
        .publishSignedExecutionPayload(
            expectedContents, Optional.of(BroadcastValidationLevel.GOSSIP));
    // the beacon node is not asked for the execution payload again
    verify(validatorApiChannel, never()).createUnsignedExecutionPayload(any(), any());
    verify(validatorLogger)
        .logExecutionPayloadDuty(
            eq(executionPayload.getSlot()),
            eq(executionPayload.getBuilderIndex()),
            eq(executionPayload.getBeaconBlockRoot()),
            any());
  }

  @Test
  public void executionPayloadReturnedWithBlockFailureLogsAnError() {
    final ExecutionPayloadEnvelope executionPayload =
        dataStructureUtil.randomSignedExecutionPayloadEnvelope(42).getMessage();
    final IllegalStateException exception = new IllegalStateException("oopsy");
    when(signer.signExecutionPayloadEnvelope(executionPayload, fork))
        .thenReturn(SafeFuture.failedFuture(exception));

    duty.onSelfBuiltPayloadIncludedWithBlock(
        validator, fork, executionPayload, List.of(), List.of());
    asyncRunner.executeDueActions();

    verify(validatorLogger)
        .executionPayloadDutyFailed(
            eq(executionPayload.getSlot()),
            eq(executionPayload.getBuilderIndex()),
            argThat(throwable -> throwable.getCause().equals(exception)));
    verify(validatorApiChannel, never())
        .publishSignedExecutionPayload(any(SignedExecutionPayloadEnvelopeContents.class), any());
  }
}
