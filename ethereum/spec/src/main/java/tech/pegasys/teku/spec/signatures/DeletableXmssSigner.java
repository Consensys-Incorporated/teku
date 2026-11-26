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

package tech.pegasys.teku.spec.signatures;

import java.util.List;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.StampedLock;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingFutureSupplier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * Lets an {@link XmssSigner} be deleted while it is in use, as {@link DeletableSigner} does for
 * BLS. Deletion waits for in-flight requests to finish, and every request after it fails with
 * {@link SignerNotActiveException}.
 */
public class DeletableXmssSigner implements XmssSigner {
  private final XmssSigner delegate;
  private boolean deleted = false;
  private final ReadWriteLock lock = new StampedLock().asReadWriteLock();
  private final Lock readLock = lock.readLock();

  public DeletableXmssSigner(final XmssSigner delegate) {
    this.delegate = delegate;
  }

  @Override
  public void delete() {
    lock.writeLock().lock();
    try {
      deleted = true;
      delegate.delete();
    } finally {
      lock.writeLock().unlock();
    }
  }

  @Override
  public XmssPublicKey getPublicKey() {
    return delegate.getPublicKey();
  }

  @Override
  public SafeFuture<XmssSignature> signBlock(final BeaconBlock block, final ForkInfo forkInfo) {
    return whileActive(() -> delegate.signBlock(block, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signAttestationData(
      final AttestationData attestationData, final ForkInfo forkInfo) {
    return whileActive(() -> delegate.signAttestationData(attestationData, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signAggregateAndProof(
      final AggregateAndProofPq aggregateAndProof, final ForkInfo forkInfo) {
    return whileActive(() -> delegate.signAggregateAndProof(aggregateAndProof, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signAggregateHeader(
      final AggregateHeader aggregateHeader, final ForkInfo forkInfo) {
    return whileActive(() -> delegate.signAggregateHeader(aggregateHeader, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signPayloadAttestationData(
      final PayloadAttestationData payloadAttestationData, final ForkInfo forkInfo) {
    return whileActive(() -> delegate.signPayloadAttestationData(payloadAttestationData, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signProposerPreferences(
      final ProposerPreferences preferences, final ForkInfo forkInfo) {
    return whileActive(() -> delegate.signProposerPreferences(preferences, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signExecutionPayloadEnvelope(
      final ExecutionPayloadEnvelope envelope, final ForkInfo forkInfo) {
    return whileActive(() -> delegate.signExecutionPayloadEnvelope(envelope, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signAtReservedLeaf(final Bytes32 signingRoot) {
    return whileActive(() -> delegate.signAtReservedLeaf(signingRoot));
  }

  @Override
  public SafeFuture<Integer> prepareForSlot(final UInt64 slot) {
    return whileActive(() -> delegate.prepareForSlot(slot));
  }

  @Override
  public SafeFuture<List<Bytes32>> computeVrfProof(final UInt64 slot) {
    return whileActive(() -> delegate.computeVrfProof(slot));
  }

  private <T> SafeFuture<T> whileActive(final ExceptionThrowingFutureSupplier<T> supplier) {
    readLock.lock();
    final SafeFuture<T> future =
        deleted ? SafeFuture.failedFuture(new SignerNotActiveException()) : SafeFuture.of(supplier);

    return future.alwaysRun(readLock::unlock);
  }
}
