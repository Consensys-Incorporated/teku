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

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.storage.store.KeyValueStore;
import tech.pegasys.teku.storage.store.MemKeyValueStore;

class MetadataMessagesFactoryTest {

  private static final String SEQ_NUMBER_STORE_KEY = "local-metadata-seqno";

  private final KeyValueStore<String, Bytes> kvStore = new MemKeyValueStore<>();

  @Test
  void shouldStartFromOneWithEmptyStore() {
    final MetadataMessagesFactory factory = new MetadataMessagesFactory(kvStore);

    assertThat(factory.createPingMessage().getSeqNumber()).isEqualTo(UInt64.ONE);
    assertThat(storedSeqNumber()).isEqualTo(UInt64.ONE);
  }

  @Test
  void shouldPersistSeqNumberOnEachUpdate() {
    final MetadataMessagesFactory factory = new MetadataMessagesFactory(kvStore);

    factory.updateAttestationSubnetIds(List.of(1, 2));
    assertThat(storedSeqNumber()).isEqualTo(UInt64.valueOf(2));

    factory.updateSyncCommitteeSubnetIds(List.of(0));
    assertThat(storedSeqNumber()).isEqualTo(UInt64.valueOf(3));

    factory.updateCustodyGroupCount(UInt64.valueOf(4));
    assertThat(storedSeqNumber()).isEqualTo(UInt64.valueOf(4));
    assertThat(factory.createPingMessage().getSeqNumber()).isEqualTo(UInt64.valueOf(4));
  }

  @Test
  void shouldIncreaseSeqNumberAfterRestart() {
    final MetadataMessagesFactory beforeRestart = new MetadataMessagesFactory(kvStore);
    beforeRestart.updateAttestationSubnetIds(List.of(1, 2));
    beforeRestart.updateSyncCommitteeSubnetIds(List.of(0));
    beforeRestart.updateCustodyGroupCount(UInt64.valueOf(4));
    final UInt64 seqNumberBeforeRestart = beforeRestart.createPingMessage().getSeqNumber();

    final MetadataMessagesFactory afterRestart = new MetadataMessagesFactory(kvStore);

    assertThat(afterRestart.createPingMessage().getSeqNumber())
        .isGreaterThan(seqNumberBeforeRestart);
  }

  @Test
  void shouldIncreaseSeqNumberAfterRestartWithoutUpdates() {
    final UInt64 firstSeqNumber =
        new MetadataMessagesFactory(kvStore).createPingMessage().getSeqNumber();

    final UInt64 secondSeqNumber =
        new MetadataMessagesFactory(kvStore).createPingMessage().getSeqNumber();

    assertThat(secondSeqNumber).isGreaterThan(firstSeqNumber);
  }

  private UInt64 storedSeqNumber() {
    return kvStore.get(SEQ_NUMBER_STORE_KEY).map(Bytes::toLong).map(UInt64::valueOf).orElseThrow();
  }
}
