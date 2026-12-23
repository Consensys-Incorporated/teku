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

import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.PingMessage;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.MetadataMessage;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.MetadataMessageSchema;
import tech.pegasys.teku.statetransition.CustodyGroupCountChannel;
import tech.pegasys.teku.storage.store.KeyValueStore;

public class MetadataMessagesFactory implements CustodyGroupCountChannel {
  private static final Logger LOG = LogManager.getLogger();
  @VisibleForTesting static final String SEQ_NUMBER_STORE_KEY = "local-metadata-seqno";

  private final KeyValueStore<String, Bytes> kvStore;
  private final AtomicLong seqNumberGenerator;
  private Set<Integer> attestationSubnetIds = Set.of();
  private Set<Integer> syncCommitteeSubnetIds = Set.of();
  private Optional<UInt64> custodyGroupCount = Optional.empty();

  public MetadataMessagesFactory(final KeyValueStore<String, Bytes> kvStore) {
    this.kvStore = kvStore;
    // The metadata restored after a restart is not known yet, so always bump the stored value to
    // never go backwards from what peers saw before the restart
    final long initialSeqNumber =
        kvStore.get(SEQ_NUMBER_STORE_KEY).map(stored -> stored.toLong() + 1).orElse(0L);
    this.seqNumberGenerator = new AtomicLong(initialSeqNumber);
    persistSeqNumber(initialSeqNumber);
  }

  public synchronized void updateAttestationSubnetIds(
      final Iterable<Integer> attestationSubnetIds) {
    final Set<Integer> newAttestationSubnetIds = ImmutableSet.copyOf(attestationSubnetIds);
    if (newAttestationSubnetIds.equals(this.attestationSubnetIds)) {
      return;
    }
    handleUpdate();
    this.attestationSubnetIds = newAttestationSubnetIds;
  }

  public synchronized void updateSyncCommitteeSubnetIds(
      final Iterable<Integer> syncCommitteeSubnetIds) {
    final Set<Integer> newSyncCommitteeSubnetIds = ImmutableSet.copyOf(syncCommitteeSubnetIds);
    if (newSyncCommitteeSubnetIds.equals(this.syncCommitteeSubnetIds)) {
      return;
    }
    handleUpdate();
    this.syncCommitteeSubnetIds = newSyncCommitteeSubnetIds;
  }

  public synchronized void updateCustodyGroupCount(final UInt64 custodyGroupCount) {
    final Optional<UInt64> newCustodyGroupCount = Optional.of(custodyGroupCount);
    if (newCustodyGroupCount.equals(this.custodyGroupCount)) {
      return;
    }
    handleUpdate();
    this.custodyGroupCount = newCustodyGroupCount;
    LOG.info("Updating custody group count {}", custodyGroupCount);
  }

  @Override
  public void onGroupCountUpdate(final int custodyGroupCount, final int samplingGroupCount) {
    // cgc + earliest available slot completely reflects the current synced status
    updateCustodyGroupCount(UInt64.valueOf(custodyGroupCount));
  }

  /**
   * Must be called while holding this object's monitor, before the new metadata is applied. The
   * next seq number is persisted first so that a failed write never exposes a seq number (in pings
   * or metadata) that was not stored, which could otherwise be reused for different metadata after
   * a restart.
   */
  private void handleUpdate() {
    final long nextSeqNumber = seqNumberGenerator.get() + 1;
    persistSeqNumber(nextSeqNumber);
    seqNumberGenerator.set(nextSeqNumber);
  }

  private void persistSeqNumber(final long seqNumber) {
    kvStore.put(SEQ_NUMBER_STORE_KEY, Bytes.ofUnsignedLong(seqNumber));
  }

  public synchronized MetadataMessage createMetadataMessage(final MetadataMessageSchema<?> schema) {
    final MetadataMessage metadataMessage =
        schema.create(
            getCurrentSeqNumber(), attestationSubnetIds, syncCommitteeSubnetIds, custodyGroupCount);
    LOG.debug("Created metadata message {}", metadataMessage);
    return metadataMessage;
  }

  public PingMessage createPingMessage() {
    return new PingMessage(getCurrentSeqNumber());
  }

  private UInt64 getCurrentSeqNumber() {
    return UInt64.valueOf(seqNumberGenerator.get());
  }
}
