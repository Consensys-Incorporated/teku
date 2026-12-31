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

package tech.pegasys.teku.networking.eth2;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.Waiter.waitFor;
import static tech.pegasys.teku.spec.constants.NetworkConstants.MAX_CONCURRENT_REQUESTS;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.peers.Eth2Peer;
import tech.pegasys.teku.networking.p2p.peer.Peer;
import tech.pegasys.teku.networking.p2p.peer.Transport;
import tech.pegasys.teku.networking.p2p.rpc.RpcResponseListener;
import tech.pegasys.teku.storage.api.StorageQueryChannel;
import tech.pegasys.teku.storage.api.StubStorageQueryChannel;

public class ConcurrentRequestsIntegrationTest {

  private final Eth2P2PNetworkFactory networkFactory = new Eth2P2PNetworkFactory();

  /** The blocks by range requests that reached the remote node, which answers once completed. */
  private final List<SafeFuture<Optional<UInt64>>> receivedRequests = new CopyOnWriteArrayList<>();

  private final StorageQueryChannel slowStorage =
      new StubStorageQueryChannel() {
        @Override
        public SafeFuture<Optional<UInt64>> getEarliestAvailableBlockSlot() {
          final SafeFuture<Optional<UInt64>> request = new SafeFuture<>();
          receivedRequests.add(request);
          return request;
        }
      };

  @AfterEach
  public void tearDown() throws Exception {
    networkFactory.stopAll();
  }

  @ParameterizedTest
  @EnumSource(names = {"TCP", "QUIC"})
  public void shouldNotExceedMaxConcurrentRequestsToSlowPeer(final Transport transport)
      throws Exception {
    final Eth2Peer peer = connectToSlowPeer(transport);

    final List<SafeFuture<Void>> requests = requestBlocks(peer, MAX_CONCURRENT_REQUESTS + 1);

    waitFor(
        () -> assertThat(receivedRequests).hasSizeGreaterThanOrEqualTo(MAX_CONCURRENT_REQUESTS));
    // Another protocol is not held back. Its round trip gives an extra request time to arrive.
    waitFor(peer.sendPing());
    assertThat(receivedRequests).hasSize(MAX_CONCURRENT_REQUESTS);

    receivedRequests.getFirst().complete(Optional.of(UInt64.ZERO));
    waitFor(() -> assertThat(receivedRequests).hasSize(MAX_CONCURRENT_REQUESTS + 1));

    receivedRequests.forEach(request -> request.complete(Optional.of(UInt64.ZERO)));
    for (final SafeFuture<Void> request : requests) {
      waitFor(request);
    }
  }

  @ParameterizedTest
  @EnumSource(names = {"TCP", "QUIC"})
  public void shouldFailQueuedRequestsWhenSlowPeerDisconnects(final Transport transport)
      throws Exception {
    final Eth2Peer peer = connectToSlowPeer(transport);
    final List<SafeFuture<Void>> requests = requestBlocks(peer, MAX_CONCURRENT_REQUESTS + 3);
    waitFor(
        () -> assertThat(receivedRequests).hasSizeGreaterThanOrEqualTo(MAX_CONCURRENT_REQUESTS));

    peer.disconnectImmediately(Optional.empty(), true);

    waitFor(() -> assertThat(requests).allMatch(SafeFuture::isDone));
    assertThat(requests.subList(MAX_CONCURRENT_REQUESTS, requests.size()))
        .allMatch(SafeFuture::isCompletedExceptionally);
    assertThat(receivedRequests).hasSize(MAX_CONCURRENT_REQUESTS);
  }

  private Eth2Peer connectToSlowPeer(final Transport transport) throws Exception {
    final Eth2P2PNetwork local = networkFactory.builder().startNetwork();
    final Eth2P2PNetwork remote =
        networkFactory.builder().historicalChainData(slowStorage).startNetwork();
    final String remoteAddress =
        remote.getNodeAddresses().stream()
            .filter(address -> address.contains("/quic") == (transport == Transport.QUIC))
            .findFirst()
            .orElseThrow();
    final Peer connection = waitFor(local.connect(local.createPeerAddress(remoteAddress)));
    assertThat(connection.getTransport()).isEqualTo(transport);
    waitFor(() -> assertThat(local.getPeer(remote.getNodeId())).isPresent());
    return local.getPeer(remote.getNodeId()).orElseThrow();
  }

  private List<SafeFuture<Void>> requestBlocks(final Eth2Peer peer, final int count) {
    // After the remote node's head, so that the response is empty
    final UInt64 startSlot = UInt64.valueOf(5);
    return IntStream.range(0, count)
        .mapToObj(
            __ ->
                peer.requestBlocksByRange(
                    startSlot, UInt64.ONE, RpcResponseListener.from(block -> {})))
        .toList();
  }
}
