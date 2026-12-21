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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;

import java.util.List;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.MetadataMessage;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.MetadataMessageSchema;
import tech.pegasys.teku.storage.store.KeyValueStore;
import tech.pegasys.teku.storage.store.MemKeyValueStore;

class MetadataMessagesFactoryTest {

  private final Spec spec = TestSpecFactory.createMinimalFulu();
  private final MetadataMessageSchema<?> metadataSchema =
      spec.getGenesisSchemaDefinitions().getMetadataMessageSchema();
  private final KeyValueStore<String, Bytes> kvStore = spy(new MemKeyValueStore<>());

  @Test
  void shouldStartFromZeroAndIncreaseOnEachStart() {
    for (long expected = 0; expected < 3; expected++) {
      final MetadataMessagesFactory factory = new MetadataMessagesFactory(kvStore);

      assertThat(factory.createPingMessage().getSeqNumber()).isEqualTo(UInt64.valueOf(expected));
      assertThat(storedSeqNumber()).isEqualTo(UInt64.valueOf(expected));
    }
  }

  @Test
  void shouldPersistSeqNumberOnEachUpdate() {
    final MetadataMessagesFactory factory = new MetadataMessagesFactory(kvStore);

    factory.updateAttestationSubnetIds(List.of(1, 2));
    assertThat(storedSeqNumber()).isEqualTo(UInt64.ONE);

    factory.updateSyncCommitteeSubnetIds(List.of(0));
    assertThat(storedSeqNumber()).isEqualTo(UInt64.valueOf(2));

    factory.updateCustodyGroupCount(UInt64.valueOf(4));
    assertThat(storedSeqNumber()).isEqualTo(UInt64.valueOf(3));
    assertThat(factory.createPingMessage().getSeqNumber()).isEqualTo(UInt64.valueOf(3));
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
  void shouldNotIncreaseSeqNumberWhenValuesAreUnchanged() {
    final MetadataMessagesFactory factory = new MetadataMessagesFactory(kvStore);
    factory.updateAttestationSubnetIds(List.of(1, 2));
    factory.updateSyncCommitteeSubnetIds(List.of(0));
    factory.updateCustodyGroupCount(UInt64.valueOf(4));
    assertThat(storedSeqNumber()).isEqualTo(UInt64.valueOf(3));

    // same subnets in a different collection type and order
    factory.updateAttestationSubnetIds(Set.of(2, 1));
    factory.updateSyncCommitteeSubnetIds(Set.of(0));
    factory.updateCustodyGroupCount(UInt64.valueOf(4));

    assertThat(storedSeqNumber()).isEqualTo(UInt64.valueOf(3));
    assertThat(factory.createPingMessage().getSeqNumber()).isEqualTo(UInt64.valueOf(3));
  }

  @Test
  void shouldNotExposeNewSeqNumberOrMetadataWhenPersistingFails() {
    final MetadataMessagesFactory factory = new MetadataMessagesFactory(kvStore);
    factory.updateAttestationSubnetIds(List.of(1));
    final MetadataMessage metadataBeforeFailure = factory.createMetadataMessage(metadataSchema);

    doThrow(new RuntimeException("disk full")).when(kvStore).put(anyString(), any());

    assertThatThrownBy(() -> factory.updateAttestationSubnetIds(List.of(1, 2)))
        .hasMessage("disk full");
    assertThatThrownBy(() -> factory.updateSyncCommitteeSubnetIds(List.of(0)))
        .hasMessage("disk full");
    assertThatThrownBy(() -> factory.updateCustodyGroupCount(UInt64.valueOf(4)))
        .hasMessage("disk full");

    assertThat(factory.createPingMessage().getSeqNumber()).isEqualTo(UInt64.ONE);
    assertThat(factory.createMetadataMessage(metadataSchema)).isEqualTo(metadataBeforeFailure);
    assertThat(storedSeqNumber()).isEqualTo(UInt64.ONE);
  }

  @Test
  void shouldApplyUpdateThatPreviouslyFailedToPersist() {
    final MetadataMessagesFactory factory = new MetadataMessagesFactory(kvStore);
    doThrow(new RuntimeException("disk full")).when(kvStore).put(anyString(), any());
    assertThatThrownBy(() -> factory.updateAttestationSubnetIds(List.of(1, 2)))
        .hasMessage("disk full");

    doCallRealMethod().when(kvStore).put(anyString(), any());
    factory.updateAttestationSubnetIds(List.of(1, 2));

    assertThat(storedSeqNumber()).isEqualTo(UInt64.ONE);
    assertThat(factory.createPingMessage().getSeqNumber()).isEqualTo(UInt64.ONE);
  }

  private UInt64 storedSeqNumber() {
    return kvStore
        .get(MetadataMessagesFactory.SEQ_NUMBER_STORE_KEY)
        .map(Bytes::toLong)
        .map(UInt64::valueOf)
        .orElseThrow();
  }
}
