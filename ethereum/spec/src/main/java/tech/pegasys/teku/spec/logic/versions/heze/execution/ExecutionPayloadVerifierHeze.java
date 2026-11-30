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

package tech.pegasys.teku.spec.logic.versions.heze.execution;

import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.heze.ExecutionPayloadBidHeze;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequestsDataCodec;
import tech.pegasys.teku.spec.logic.common.execution.ExecutionPayloadVerificationException;
import tech.pegasys.teku.spec.logic.versions.gloas.execution.ExecutionPayloadVerifierGloas;
import tech.pegasys.teku.spec.logic.versions.heze.helpers.BeaconStateAccessorsHeze;
import tech.pegasys.teku.spec.logic.versions.heze.helpers.MiscHelpersHeze;

public class ExecutionPayloadVerifierHeze extends ExecutionPayloadVerifierGloas {

  public ExecutionPayloadVerifierHeze(
      final MiscHelpersHeze miscHelpers,
      final BeaconStateAccessorsHeze beaconStateAccessors,
      final ExecutionRequestsDataCodec executionRequestsDataCodec) {
    super(miscHelpers, beaconStateAccessors, executionRequestsDataCodec);
  }

  @Override
  protected void verifyAdditionalBidCommitments(
      final ExecutionPayloadEnvelope envelope, final ExecutionPayloadBid committedBid)
      throws ExecutionPayloadVerificationException {
    if (!(committedBid instanceof final ExecutionPayloadBidHeze hezeBid)
        || envelope.getOmissionClaims().isEmpty()
        || !hezeBid
            .getOmissionClaimsRoot()
            .equals(envelope.getOmissionClaims().orElseThrow().hashTreeRoot())) {
      throw new ExecutionPayloadVerificationException(
          "Omission claims root of the committed bid is not consistent with the omission claims of the envelope");
    }
  }
}
