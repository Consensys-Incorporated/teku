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

package tech.pegasys.teku.networking.eth2.rpc.beaconchain.methods;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.EmptyMessage.EMPTY_MESSAGE;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.networking.eth2.peers.Eth2Peer;
import tech.pegasys.teku.networking.eth2.rpc.core.ResponseCallback;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.MetadataMessage;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.versions.fulu.MetadataMessageFulu;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.versions.pq.MetadataMessagePq;
import tech.pegasys.teku.storage.store.MemKeyValueStore;

class MetadataMessageHandlerTest {

  private static final String PROTOCOL_ID_V3 = "/eth2/beacon_chain/req/metadata/3/ssz_snappy";
  private static final String PROTOCOL_ID_V4 = "/eth2/beacon_chain/req/metadata/4/ssz_snappy";

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final MetadataMessagesFactory metadataMessagesFactory =
      new MetadataMessagesFactory(new MemKeyValueStore<>());
  private final Eth2Peer peer = mock(Eth2Peer.class);

  @SuppressWarnings("unchecked")
  private final ResponseCallback<MetadataMessage> callback = mock(ResponseCallback.class);

  private final MetadataMessageHandler handler =
      new MetadataMessageHandler(spec, metadataMessagesFactory);

  @BeforeEach
  void setUp() {
    when(peer.approveRequest()).thenReturn(true);
    metadataMessagesFactory.updateAttestationSubnetIds(List.of(0));
    metadataMessagesFactory.updateSyncCommitteeSubnetIds(List.of(1));
    metadataMessagesFactory.updateCustodyGroupCount(UInt64.valueOf(4));
  }

  @Test
  void shouldRespondWithTheMetadataWithoutSyncnetsToVersion4() {
    handler.onIncomingMessage(PROTOCOL_ID_V4, peer, EMPTY_MESSAGE, callback);

    final MetadataMessage response = respondedMessage();
    assertThat(response).isInstanceOf(MetadataMessagePq.class);
    assertThat(response.getOptionalSyncnets()).isEmpty();
    assertThat(response.getAttnets().getAllSetBits().toIntArray()).containsExactly(0);
    assertThat(response.getOptionalCustodyGroupCount()).contains(UInt64.valueOf(4));
  }

  @Test
  void shouldStillRespondToVersion3() {
    handler.onIncomingMessage(PROTOCOL_ID_V3, peer, EMPTY_MESSAGE, callback);

    assertThat(respondedMessage()).isInstanceOf(MetadataMessageFulu.class);
  }

  private MetadataMessage respondedMessage() {
    final ArgumentCaptor<MetadataMessage> captor = ArgumentCaptor.forClass(MetadataMessage.class);
    verify(callback).respondAndCompleteSuccessfully(captor.capture());
    return captor.getValue();
  }
}
