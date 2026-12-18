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

package tech.pegasys.teku.beacon.sync.gossip.executionpayloads;

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.beacon.sync.fetch.FetchTaskFactory;
import tech.pegasys.teku.beacon.sync.forward.ForwardSyncService;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.service.serviceutils.ServiceFacade;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.statetransition.execution.ExecutionPayloadManager;
import tech.pegasys.teku.statetransition.execution.ReceivedExecutionPayloadEventsChannel;
import tech.pegasys.teku.statetransition.payloadattestation.PayloadAttestationPool;
import tech.pegasys.teku.statetransition.util.PendingPool;
import tech.pegasys.teku.storage.client.RecentChainData;

public interface RecentExecutionPayloadsFetcher
    extends ServiceFacade, ReceivedExecutionPayloadEventsChannel {

  RecentExecutionPayloadsFetcher NOOP =
      new RecentExecutionPayloadsFetcher() {
        @Override
        public void subscribeExecutionPayloadFetched(final ExecutionPayloadSubscriber subscriber) {}

        @Override
        public void requestRecentExecutionPayload(final Bytes32 beaconBlockRoot) {}

        @Override
        public void onPayloadDue(final UInt64 slot) {}

        @Override
        public void cancelRecentExecutionPayloadRequest(final Bytes32 beaconBlockRoot) {}

        @Override
        public SafeFuture<?> start() {
          return SafeFuture.COMPLETE;
        }

        @Override
        public SafeFuture<?> stop() {
          return SafeFuture.COMPLETE;
        }

        @Override
        public boolean isRunning() {
          return false;
        }

        @Override
        public void onExecutionPayloadValidated(
            final SignedExecutionPayloadEnvelope executionPayload) {}

        @Override
        public void onExecutionPayloadAvailable(
            final SignedExecutionPayloadEnvelope executionPayload) {}

        @Override
        public void onExecutionPayloadImported(
            final SignedExecutionPayloadEnvelope executionPayload,
            final boolean executionOptimistic) {}
      };

  static RecentExecutionPayloadsFetcher create(
      final Spec spec,
      final AsyncRunner asyncRunner,
      final ForwardSyncService forwardSyncService,
      final FetchTaskFactory fetchTaskFactory,
      final ExecutionPayloadManager executionPayloadManager,
      final PayloadAttestationPool payloadAttestationPool,
      final PendingPool<PayloadAttestationMessage> pendingPayloadAttestationsPool,
      final RecentChainData recentChainData) {
    final RecentExecutionPayloadsFetcher recentExecutionPayloadsFetcher;
    if (spec.isMilestoneSupported(SpecMilestone.GLOAS)) {
      recentExecutionPayloadsFetcher =
          RecentExecutionPayloadsFetchService.create(
              asyncRunner,
              forwardSyncService,
              fetchTaskFactory,
              executionPayloadManager,
              payloadAttestationPool,
              pendingPayloadAttestationsPool,
              recentChainData);
    } else {
      recentExecutionPayloadsFetcher = RecentExecutionPayloadsFetcher.NOOP;
    }

    return recentExecutionPayloadsFetcher;
  }

  void subscribeExecutionPayloadFetched(ExecutionPayloadSubscriber subscriber);

  void requestRecentExecutionPayload(Bytes32 beaconBlockRoot);

  /**
   * Called at payload due. Fetches the payload of the head block if the head is from this slot and
   * its payload hasn't been imported, which happens when the payload was missed or dropped. The
   * fetch is retried within the slot and given up once the slot is over.
   */
  void onPayloadDue(UInt64 slot);

  void cancelRecentExecutionPayloadRequest(Bytes32 beaconBlockRoot);
}
