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

package tech.pegasys.teku.validator.coordinator.publisher;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.exceptions.ExceptionUtil;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.gossip.DataColumnSidecarGossipChannel;
import tech.pegasys.teku.networking.eth2.gossip.ExecutionPayloadGossipChannel;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelopeContents;
import tech.pegasys.teku.spec.datastructures.validator.BroadcastValidationLevel;
import tech.pegasys.teku.statetransition.blobs.RemoteOrigin;
import tech.pegasys.teku.statetransition.datacolumns.DataColumnSidecarImportChannel;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadManager;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.validator.api.PublishSignedExecutionPayloadResult;
import tech.pegasys.teku.validator.coordinator.DataColumnSidecarCreationException;
import tech.pegasys.teku.validator.coordinator.ExecutionPayloadFactory;

public class ExecutionPayloadPublisherGloas implements ExecutionPayloadPublisher {

  private static final Logger LOG = LogManager.getLogger();

  private final Spec spec;
  private final AsyncRunner asyncRunner;
  private final TimeProvider timeProvider;
  private final ExecutionPayloadFactory executionPayloadFactory;
  private final ExecutionPayloadGossipChannel executionPayloadGossipChannel;
  private final DataColumnSidecarGossipChannel dataColumnSidecarGossipChannel;
  private final DataColumnSidecarImportChannel dataColumnSidecarImportChannel;
  private final ExecutionPayloadManager executionPayloadManager;
  private final RecentChainData recentChainData;
  private final boolean gossipDataColumnSidecarsAfterExecutionPayload;

  public ExecutionPayloadPublisherGloas(
      final Spec spec,
      final AsyncRunner asyncRunner,
      final TimeProvider timeProvider,
      final ExecutionPayloadFactory executionPayloadFactory,
      final ExecutionPayloadGossipChannel executionPayloadGossipChannel,
      final DataColumnSidecarGossipChannel dataColumnSidecarGossipChannel,
      final DataColumnSidecarImportChannel dataColumnSidecarImportChannel,
      final ExecutionPayloadManager executionPayloadManager,
      final RecentChainData recentChainData,
      final boolean gossipDataColumnSidecarsAfterExecutionPayload) {
    this.spec = spec;
    this.asyncRunner = asyncRunner;
    this.timeProvider = timeProvider;
    this.executionPayloadFactory = executionPayloadFactory;
    this.executionPayloadGossipChannel = executionPayloadGossipChannel;
    this.dataColumnSidecarGossipChannel = dataColumnSidecarGossipChannel;
    this.dataColumnSidecarImportChannel = dataColumnSidecarImportChannel;
    this.executionPayloadManager = executionPayloadManager;
    this.recentChainData = recentChainData;
    this.gossipDataColumnSidecarsAfterExecutionPayload =
        gossipDataColumnSidecarsAfterExecutionPayload;
  }

  @Override
  public SafeFuture<PublishSignedExecutionPayloadResult> publishSignedExecutionPayload(
      final SignedExecutionPayloadEnvelope signedExecutionPayload,
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    return publishSignedExecutionPayload(
        signedExecutionPayload,
        SafeFuture.of(
            () -> executionPayloadFactory.createDataColumnSidecars(signedExecutionPayload)),
        broadcastValidationLevel);
  }

  @Override
  public SafeFuture<PublishSignedExecutionPayloadResult> publishSignedExecutionPayload(
      final SignedExecutionPayloadEnvelopeContents signedExecutionPayloadEnvelopeContents,
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    return publishSignedExecutionPayload(
        signedExecutionPayloadEnvelopeContents.getSignedExecutionPayloadEnvelope(),
        SafeFuture.of(
            () ->
                executionPayloadFactory.createDataColumnSidecars(
                    signedExecutionPayloadEnvelopeContents)),
        broadcastValidationLevel);
  }

  /**
   * The data column sidecars are built concurrently with the broadcast validation, but both must
   * have completed before anything is published: a failure to build the sidecars (for example when
   * the blobs are not cached for a stateful submission) must prevent the execution payload from
   * being broadcast. Gossiping an envelope whose columns cannot be made available is pointless, as
   * no honest node adds such a payload to its store.
   */
  private SafeFuture<PublishSignedExecutionPayloadResult> publishSignedExecutionPayload(
      final SignedExecutionPayloadEnvelope signedExecutionPayload,
      final SafeFuture<List<DataColumnSidecar>> dataColumnSidecarsFuture,
      final Optional<BroadcastValidationLevel> broadcastValidationLevel) {
    final Bytes32 beaconBlockRoot = signedExecutionPayload.getBeaconBlockRoot();
    return executionPayloadManager
        .validateAndImportExecutionPayloadForBroadcast(
            signedExecutionPayload, broadcastValidationLevel)
        .thenComposeCombined(
            recoverDataColumnSidecarCreationFailure(dataColumnSidecarsFuture, beaconBlockRoot),
            (validateAndImportResult, dataColumnSidecarsResult) -> {
              final InternalValidationResult validationResult =
                  validateAndImportResult.validationResult();
              if (!validationResult.isAccept()) {
                return SafeFuture.completedFuture(
                    PublishSignedExecutionPayloadResult.rejected(
                        beaconBlockRoot,
                        "Failed broadcast validation"
                            + validationResult
                                .getDescription()
                                .map(description -> ": " + description)
                                .orElse("")));
              }
              if (dataColumnSidecarsResult.rejectionReason().isPresent()) {
                // the payload is valid but we cannot make its columns available, so the caller is
                // told it was not published while the import is left to complete on its own
                validateAndImportResult.importResult().ifPresent(future -> future.finishError(LOG));
                return SafeFuture.completedFuture(
                    PublishSignedExecutionPayloadResult.rejected(
                        beaconBlockRoot, dataColumnSidecarsResult.rejectionReason().get()));
              }
              publishExecutionPayloadAndDataColumnSidecars(
                  signedExecutionPayload, dataColumnSidecarsResult.dataColumnSidecars());
              return validateAndImportResult
                  .importResult()
                  .orElseThrow(() -> new IllegalStateException("ACCEPT without import future"))
                  .thenApply(
                      importResult ->
                          importResult.isSuccessful()
                              ? PublishSignedExecutionPayloadResult.success(beaconBlockRoot)
                              : PublishSignedExecutionPayloadResult.notImported(
                                  beaconBlockRoot, importResult.getFailureReason().name()));
            });
  }

  /**
   * A {@link DataColumnSidecarCreationException} is caused by the submission itself rather than by
   * an internal failure, so it is turned into a rejection reason the caller can act on instead of
   * being propagated as an error. Any other failure is left to propagate.
   */
  private SafeFuture<DataColumnSidecarsResult> recoverDataColumnSidecarCreationFailure(
      final SafeFuture<List<DataColumnSidecar>> dataColumnSidecarsFuture,
      final Bytes32 beaconBlockRoot) {
    return dataColumnSidecarsFuture
        .thenApply(DataColumnSidecarsResult::created)
        .exceptionallyCompose(
            error ->
                ExceptionUtil.getCause(error, DataColumnSidecarCreationException.class)
                    .map(
                        creationException ->
                            onDataColumnSidecarCreationFailure(creationException, beaconBlockRoot))
                    .orElseGet(() -> SafeFuture.failedFuture(error)));
  }

  /**
   * Every {@link DataColumnSidecarCreationException} means the cached blob data cannot be used for
   * this envelope, either because it is absent or because it belongs to a different payload. That
   * only prevents publication when the block actually commits to blobs: a block with no blob KZG
   * commitments needs no sidecars, so the envelope is published with an empty list rather than
   * rejected. When the block cannot be found we assume blobs are needed and reject.
   *
   * <p>An envelope that is invalid in its own right is still rejected, because the broadcast
   * validation result is checked before these sidecars are used.
   */
  private SafeFuture<DataColumnSidecarsResult> onDataColumnSidecarCreationFailure(
      final DataColumnSidecarCreationException creationException, final Bytes32 beaconBlockRoot) {
    return recentChainData
        .retrieveBlockByRoot(beaconBlockRoot)
        .thenApply(
            maybeBlock -> {
              final boolean commitsToBlobs =
                  maybeBlock
                      .flatMap(block -> block.getBody().getOptionalSignedExecutionPayloadBid())
                      .map(bid -> !bid.getMessage().getBlobKzgCommitments().isEmpty())
                      .orElse(true);
              if (commitsToBlobs) {
                return rejectDataColumnSidecars(creationException, beaconBlockRoot);
              }
              LOG.debug(
                  "Could not use the cached blob data for the execution payload envelope with"
                      + " beacon block root {} ({}), but the block commits to no blobs so no data"
                      + " column sidecars are needed",
                  beaconBlockRoot,
                  creationException.getMessage());
              return DataColumnSidecarsResult.created(List.of());
            });
  }

  private static DataColumnSidecarsResult rejectDataColumnSidecars(
      final DataColumnSidecarCreationException creationException, final Bytes32 beaconBlockRoot) {
    LOG.warn(
        "Unable to build the data column sidecars for the execution payload envelope with beacon"
            + " block root {}: {}",
        beaconBlockRoot,
        creationException.getMessage());
    return DataColumnSidecarsResult.rejected(creationException.getMessage());
  }

  /**
   * Either the data column sidecars to publish, or the reason why the execution payload envelope
   * must be rejected because they could not be built.
   */
  private record DataColumnSidecarsResult(
      List<DataColumnSidecar> dataColumnSidecars, Optional<String> rejectionReason) {

    static DataColumnSidecarsResult created(final List<DataColumnSidecar> dataColumnSidecars) {
      return new DataColumnSidecarsResult(dataColumnSidecars, Optional.empty());
    }

    static DataColumnSidecarsResult rejected(final String rejectionReason) {
      return new DataColumnSidecarsResult(List.of(), Optional.of(rejectionReason));
    }
  }

  /**
   * The data column sidecars are imported straight away, as the import of the execution payload
   * waits for them to be available. Their gossip, as with the blobs and the block before Gloas, by
   * default starts only once the envelope has gone out to at least one peer. Published together
   * with it, the columns fill the same peers' send queues and, on a link with little upload
   * bandwidth, hold the envelope back by seconds.
   *
   * <p>The columns wait no later than the payload due time of the slot: the envelope is timely only
   * if it is seen before then, so holding them back any longer protects nothing. The envelope's own
   * gossip is left to complete on its own.
   */
  private void publishExecutionPayloadAndDataColumnSidecars(
      final SignedExecutionPayloadEnvelope signedExecutionPayload,
      final List<DataColumnSidecar> dataColumnSidecars) {
    final SafeFuture<Void> executionPayloadGossip =
        executionPayloadGossipChannel.publishExecutionPayload(signedExecutionPayload);
    executionPayloadGossip.finishError(LOG);
    dataColumnSidecarImportChannel.importDataColumnSidecars(
        dataColumnSidecars, RemoteOrigin.LOCAL_PROPOSAL);
    final Runnable gossipDataColumnSidecars =
        () ->
            dataColumnSidecarGossipChannel.publishDataColumnSidecars(
                dataColumnSidecars, RemoteOrigin.LOCAL_PROPOSAL);
    if (gossipDataColumnSidecarsAfterExecutionPayload) {
      SafeFuture.anyOf(executionPayloadGossip, payloadDue(signedExecutionPayload.getSlot()))
          .always(gossipDataColumnSidecars);
    } else {
      gossipDataColumnSidecars.run();
    }
  }

  /** Completes at the payload due time of the slot, or straight away when it has passed. */
  private SafeFuture<Void> payloadDue(final UInt64 slot) {
    // a slot before Gloas has no payload due time to wait for
    return spec.getPayloadDueMillis(slot)
        .map(
            payloadDueMillis ->
                spec.computeTimeMillisInSlot(
                        slot, recentChainData.getGenesisTimeMillis(), payloadDueMillis)
                    .minusMinZero(timeProvider.getTimeInMillis()))
        .filter(delayMillis -> !delayMillis.isZero())
        .map(
            delayMillis -> asyncRunner.getDelayedFuture(Duration.ofMillis(delayMillis.longValue())))
        .orElse(SafeFuture.COMPLETE);
  }
}
