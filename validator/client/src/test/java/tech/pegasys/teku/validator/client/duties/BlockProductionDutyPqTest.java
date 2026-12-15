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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFuture.completedFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.infrastructure.logging.ValidatorLogger;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvent;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEvents;
import tech.pegasys.teku.infrastructure.telemetry.TimePoint;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.metadata.BlockContainerAndMetaData;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.datastructures.validator.BroadcastValidationLevel;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurement;
import tech.pegasys.teku.statetransition.cl.measurement.ClMeasurementMetrics;
import tech.pegasys.teku.statetransition.cl.measurement.OrbitMeasurement;
import tech.pegasys.teku.validator.api.FileBackedGraffitiProvider;
import tech.pegasys.teku.validator.api.SendSignedBlockResult;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.client.BuilderConfigProvider;
import tech.pegasys.teku.validator.client.ForkProvider;
import tech.pegasys.teku.validator.client.PqValidatorKeys;
import tech.pegasys.teku.validator.client.Validator;
import tech.pegasys.teku.validator.client.duties.execution.ExecutionPayloadBidEventsChannel;
import tech.pegasys.teku.validator.client.signer.MilestoneBasedBlockContainerSigner;
import tech.pegasys.teku.xmss.Vrf;
import tech.pegasys.teku.xmss.VrfTree;
import tech.pegasys.teku.xmss.XmssSignature;

/** PQ validator.md: a block reveals the proposer's VRF proof and is signed with XMSS. */
class BlockProductionDutyPqTest {

  private static final String TYPE = "block";
  private static final UInt64 SLOT = UInt64.valueOf(42);
  private static VrfTree vrfTree;

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ForkInfo fork = dataStructureUtil.randomForkInfo();
  private final Bytes32 graffiti = dataStructureUtil.randomBytes32();
  private final ForkProvider forkProvider = mock(ForkProvider.class);
  private final ValidatorApiChannel validatorApiChannel = mock(ValidatorApiChannel.class);
  private final ValidatorLogger validatorLogger = mock(ValidatorLogger.class);
  private final BuilderConfigProvider builderConfigProvider = mock(BuilderConfigProvider.class);
  private final Signer blsSigner = mock(Signer.class);
  private final XmssSigner xmssSigner = mock(XmssSigner.class);

  @BeforeAll
  static void deriveVrfTree() {
    // A tree pruned to the first 64 slots
    vrfTree = VrfTree.derive(Bytes32.fromHexStringLenient("0x42"), 0, 63);
  }

  @AfterAll
  static void closeVrfTree() {
    vrfTree.close();
  }

  @Test
  void proposesWithTheVrfRevealAndAnXmssSignature() {
    final List<Bytes> vrfProof = vrfTree.computeProof(SLOT);
    final BlockContainerAndMetaData blockContainerAndMetaData =
        dataStructureUtil.randomBlockContainerAndMetaData(
            dataStructureUtil.randomBeaconBlock(SLOT), SLOT);
    final BeaconBlock unsignedBlock = blockContainerAndMetaData.blockContainer().getBlock();
    when(validatorApiChannel.createUnsignedPqBlock(
            SLOT, vrfProof, Optional.of(graffiti), false, Optional.empty()))
        .thenReturn(completedFuture(Optional.of(blockContainerAndMetaData)));
    final XmssSignature signature = dataStructureUtil.randomXmssSignature();
    when(xmssSigner.signBlock(unsignedBlock, fork)).thenReturn(completedFuture(signature));
    final SignedBeaconBlock signedBlock =
        spec.atSlot(SLOT)
            .getSchemaDefinitions()
            .getSignedBeaconBlockSchema()
            .create(unsignedBlock, signature);
    when(validatorApiChannel.sendSignedBlock(
            signedBlock, BroadcastValidationLevel.GOSSIP, blockContainerAndMetaData.builderUrl()))
        .thenReturn(completedFuture(SendSignedBlockResult.success(signedBlock.getRoot())));

    performAndReportDuty(createDuty(Optional.of(new PqValidatorKeys(xmssSigner, vrfTree))));

    verify(validatorApiChannel)
        .sendSignedBlock(
            signedBlock, BroadcastValidationLevel.GOSSIP, blockContainerAndMetaData.builderUrl());
    assertThat(Vrf.verify(vrfTree.getRoot(), SLOT, vrfProof)).isTrue();
    assertThat(signedBlock.isXmssSigned()).isTrue();
    verify(validatorApiChannel, never())
        .createUnsignedBlock(any(), any(), any(), anyBoolean(), any());
    verifyNoInteractions(blsSigner);
    verify(validatorLogger, never()).dutyFailed(any(), any(), any(), any());
  }

  @Test
  void reportsAPublishedDutyToTheOrbitTelemetryEvents() {
    final List<TelemetryEvent> records = startOrbitMeasurement();
    try {
      final Validator validator =
          createValidator(Optional.of(new PqValidatorKeys(xmssSigner, vrfTree)));
      OrbitMeasurement.proposerDutiesLoaded(
          spec.computeEpochAtSlot(SLOT),
          List.of(
              new OrbitMeasurement.Proposer(
                  SLOT, UInt64.valueOf(3), Optional.of(validator.getPublicKey()))));
      final BlockContainerAndMetaData blockContainerAndMetaData =
          dataStructureUtil.randomBlockContainerAndMetaData(
              dataStructureUtil.randomBeaconBlock(SLOT), SLOT);
      final BeaconBlock unsignedBlock = blockContainerAndMetaData.blockContainer().getBlock();
      when(validatorApiChannel.createUnsignedPqBlock(any(), any(), any(), anyBoolean(), any()))
          .thenReturn(completedFuture(Optional.of(blockContainerAndMetaData)));
      when(xmssSigner.signBlock(unsignedBlock, fork))
          .thenReturn(completedFuture(dataStructureUtil.randomXmssSignature()));
      when(validatorApiChannel.sendSignedBlock(any(), any(), any()))
          .thenReturn(completedFuture(SendSignedBlockResult.success(unsignedBlock.getRoot())));

      performAndReportDuty(createDuty(validator));

      final Map<String, Object> completed = data(records.getLast());
      assertThat(records.getLast().name()).isEqualTo("eth.orbit.duty_completed");
      assertThat(completed)
          .containsEntry("slot", SLOT.longValue())
          .containsEntry("proposer_index", 3L)
          .containsEntry("outcome", "published")
          .containsEntry("block_root", unsignedBlock.getRoot().toHexString());
    } finally {
      OrbitMeasurement.stop();
    }
  }

  @Test
  void reportsASigningFailureToTheOrbitTelemetryEvents() {
    final List<TelemetryEvent> records = startOrbitMeasurement();
    try {
      final Validator validator = createValidator(Optional.empty());
      OrbitMeasurement.proposerDutiesLoaded(
          spec.computeEpochAtSlot(SLOT),
          List.of(
              new OrbitMeasurement.Proposer(
                  SLOT, UInt64.valueOf(3), Optional.of(validator.getPublicKey()))));

      performAndReportDuty(createDuty(validator));

      // the VRF proof, which needs the PQ keys, signs
      assertThat(records.getLast().name()).isEqualTo("eth.orbit.duty_completed");
      assertThat(data(records.getLast()))
          .containsEntry("outcome", "failed")
          .containsEntry("reason", "signing");
    } finally {
      OrbitMeasurement.stop();
    }
  }

  /** Starts the Orbit events with slot 40 current, recording them. */
  private List<TelemetryEvent> startOrbitMeasurement() {
    final List<TelemetryEvent> records = new ArrayList<>();
    final Duration slotDuration = Duration.ofSeconds(6);
    final long genesisSeconds = 1_800_000_000L;
    final long nowNanos =
        Duration.ofSeconds(genesisSeconds).plus(slotDuration.multipliedBy(40)).toNanos();
    final TelemetryEvents events =
        new TelemetryEvents() {
          @Override
          public boolean isEnabled(final String family) {
            return family.equals(OrbitMeasurement.FAMILY);
          }

          @Override
          public TimePoint now() {
            return new TimePoint("55555555-5555-4555-8555-555555555555", nowNanos, 1);
          }

          @Override
          public void publishContext(final TelemetryEvent context) {
            records.add(context);
          }

          @Override
          public void emit(final TelemetryEvent event) {
            records.add(event);
          }

          @Override
          public void close() {}
        };
    OrbitMeasurement.start(
        new OrbitMeasurement.Context(
            new ClMeasurement.Context(
                Bytes32.ZERO, UInt64.valueOf(genesisSeconds), slotDuration, "test"),
            Bytes4.fromHexString("0x01020304"),
            new OrbitMeasurement.SignatureLimits(1024, 128, 128, 2264)),
        spec,
        events,
        ClMeasurementMetrics.NOOP);
    return records;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> data(final TelemetryEvent event) {
    return (Map<String, Object>) event.data();
  }

  @Test
  void failsWithoutPqKeys() {
    performAndReportDuty(createDuty(Optional.empty()));

    verify(validatorLogger).dutyFailed(any(), any(), any(), any(IllegalStateException.class));
    verify(validatorApiChannel, never())
        .createUnsignedPqBlock(any(), any(), any(), anyBoolean(), any());
    verifyNoInteractions(blsSigner);
  }

  @Test
  void failsForASlotOutsideTheVrfTree() {
    final BlockProductionDuty duty =
        new BlockProductionDuty(
            createValidator(Optional.of(new PqValidatorKeys(xmssSigner, vrfTree))),
            UInt64.valueOf(64),
            forkProvider,
            validatorApiChannel,
            new MilestoneBasedBlockContainerSigner(spec),
            spec,
            ValidatorDutyMetrics.create(new StubMetricsSystem()),
            mock(ExecutionPayloadBidEventsChannel.class),
            builderConfigProvider);
    when(forkProvider.getForkInfo(any())).thenReturn(completedFuture(fork));
    when(builderConfigProvider.getBuilderConfig(any(), any()))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    final SafeFuture<DutyResult> result = duty.performDuty();
    assertThat(result).isCompleted();
    safeJoin(result).report(TYPE, UInt64.valueOf(64), validatorLogger);

    verify(validatorLogger).dutyFailed(any(), any(), any(), any(IllegalArgumentException.class));
    verify(validatorApiChannel, never())
        .createUnsignedPqBlock(any(), any(), any(), anyBoolean(), any());
  }

  private BlockProductionDuty createDuty(final Optional<PqValidatorKeys> pqKeys) {
    return createDuty(createValidator(pqKeys));
  }

  private BlockProductionDuty createDuty(final Validator validator) {
    when(forkProvider.getForkInfo(any())).thenReturn(completedFuture(fork));
    when(builderConfigProvider.getBuilderConfig(any(), any()))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    return new BlockProductionDuty(
        validator,
        SLOT,
        forkProvider,
        validatorApiChannel,
        new MilestoneBasedBlockContainerSigner(spec),
        spec,
        ValidatorDutyMetrics.create(new StubMetricsSystem()),
        mock(ExecutionPayloadBidEventsChannel.class),
        builderConfigProvider);
  }

  private Validator createValidator(final Optional<PqValidatorKeys> pqKeys) {
    return new Validator(
        dataStructureUtil.randomPublicKey(),
        blsSigner,
        new FileBackedGraffitiProvider(Optional.of(graffiti), Optional.empty()),
        true,
        pqKeys);
  }

  private void performAndReportDuty(final BlockProductionDuty duty) {
    final SafeFuture<DutyResult> result = duty.performDuty();
    assertThat(result).isCompleted();
    safeJoin(result).report(TYPE, SLOT, validatorLogger);
  }
}
