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

import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * Signs a validator's PQ messages with its leanXMSS key (PQ validator.md and builder.md), each over
 * the 40-byte padded signing root and at a new leaf. The BLS {@link
 * tech.pegasys.teku.spec.signatures.Signer} keeps the validator's other duties.
 */
public interface XmssSigner {

  XmssPublicKey getPublicKey();

  /** get_block_signature. */
  SafeFuture<XmssSignature> signBlock(BeaconBlock block, ForkInfo forkInfo);

  /** get_attestation_signature, for the validator's SingleAttestation. */
  SafeFuture<XmssSignature> signAttestationData(AttestationData attestationData, ForkInfo forkInfo);

  /** get_payload_attestation_message_signature. */
  SafeFuture<XmssSignature> signPayloadAttestationData(
      PayloadAttestationData payloadAttestationData, ForkInfo forkInfo);

  /** get_signed_proposer_preferences. */
  SafeFuture<XmssSignature> signProposerPreferences(
      ProposerPreferences proposerPreferences, ForkInfo forkInfo);

  /** get_execution_payload_envelope_signature, for the envelope of a self-built payload. */
  SafeFuture<XmssSignature> signExecutionPayloadEnvelope(
      ExecutionPayloadEnvelope envelope, ForkInfo forkInfo);
}
