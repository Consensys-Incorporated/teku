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

package tech.pegasys.teku.spec.signatures.xmss;

import static com.google.common.base.Preconditions.checkArgument;

import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * Signs with a leanXMSS key held in process. Each signature takes the key's next leaf from {@link
 * XmssLeafCounters}, which records the leaf as used before the key signs at it.
 */
public class LocalXmssSigner implements XmssSigner {

  private final XmssSigningKey signingKey;
  private final XmssLeafCounters leafCounters;
  private final AsyncRunner asyncRunner;
  private final SigningRootUtil signingRootUtil;

  public LocalXmssSigner(
      final Spec spec,
      final XmssSigningKey signingKey,
      final XmssLeafCounters leafCounters,
      final AsyncRunner asyncRunner) {
    this.signingKey = signingKey;
    this.leafCounters = leafCounters;
    this.asyncRunner = asyncRunner;
    this.signingRootUtil = new SigningRootUtil(spec);
  }

  @Override
  public XmssPublicKey getPublicKey() {
    return signingKey.getPublicKey();
  }

  @Override
  public SafeFuture<XmssSignature> signBlock(final BeaconBlock block, final ForkInfo forkInfo) {
    return sign(signingRootUtil.signingRootForSignBlock(block, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signAttestationData(
      final AttestationData attestationData, final ForkInfo forkInfo) {
    return sign(signingRootUtil.signingRootForSignAttestationData(attestationData, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signPayloadAttestationData(
      final PayloadAttestationData payloadAttestationData, final ForkInfo forkInfo) {
    return sign(
        signingRootUtil.signingRootForSignPayloadAttestationData(payloadAttestationData, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signProposerPreferences(
      final ProposerPreferences proposerPreferences, final ForkInfo forkInfo) {
    return sign(
        signingRootUtil.signingRootForSignProposerPreferences(proposerPreferences, forkInfo));
  }

  @Override
  public SafeFuture<XmssSignature> signExecutionPayloadEnvelope(
      final ExecutionPayloadEnvelope envelope, final ForkInfo forkInfo) {
    return sign(signingRootUtil.signingRootForSignExecutionPayloadEnvelope(envelope, forkInfo));
  }

  private SafeFuture<XmssSignature> sign(final Bytes signingRoot) {
    return SafeFuture.of(
            () -> {
              // Only a PQ message has a padded signing root: refuse others before taking a leaf
              checkArgument(
                  signingRoot.size() == XmssConstants.MESSAGE_SIZE,
                  "Expected a %s-byte PQ signing root but got %s bytes",
                  XmssConstants.MESSAGE_SIZE,
                  signingRoot.size());
              return leafCounters.takeNextLeaf(
                  signingKey.getPublicKey(),
                  signingKey.getFirstLeafIndex(),
                  signingKey.getLastLeafIndex());
            })
        .thenCompose(
            leafIndex ->
                asyncRunner.runAsync(
                    () -> SafeFuture.completedFuture(signingKey.sign(leafIndex, signingRoot))));
  }
}
