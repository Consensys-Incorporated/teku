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

package tech.pegasys.teku.statetransition.forkchoice;

import java.util.List;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.NewPayloadRequest;
import tech.pegasys.teku.spec.datastructures.execution.Transaction;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaim;
import tech.pegasys.teku.spec.executionlayer.ExecutionLayerChannel;

class ForkChoicePayloadExecutorHeze extends ForkChoicePayloadExecutorGloas {

  private final List<List<Transaction>> inclusionLists;
  private final SszList<OmissionClaim> omissionClaims;

  ForkChoicePayloadExecutorHeze(
      final SignedExecutionPayloadEnvelope signedEnvelope,
      final ExecutionLayerChannel executionLayer,
      final List<List<Transaction>> inclusionLists) {
    super(signedEnvelope, executionLayer);
    this.inclusionLists = inclusionLists;
    this.omissionClaims = signedEnvelope.getMessage().getOmissionClaims().orElseThrow();
  }

  public static ForkChoicePayloadExecutorHeze create(
      final SignedExecutionPayloadEnvelope signedEnvelope,
      final ExecutionLayerChannel executionLayer,
      final List<List<Transaction>> inclusionLists) {
    return new ForkChoicePayloadExecutorHeze(signedEnvelope, executionLayer, inclusionLists);
  }

  @Override
  protected NewPayloadRequest preparePayloadToExecute(final NewPayloadRequest payloadToExecute) {
    return new NewPayloadRequest(
        payloadToExecute.getExecutionPayload(),
        payloadToExecute.getVersionedHashes().orElseThrow(),
        payloadToExecute.getParentBeaconBlockRoot().orElseThrow(),
        payloadToExecute.getExecutionRequests().orElseThrow(),
        inclusionLists,
        omissionClaims);
  }
}
