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

package tech.pegasys.teku.validator.client;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.xmss.VrfTree;

/**
 * A validator's PQ keys: its XMSS signer, and the VRF tree its RANDAO reveals come from (PQ
 * validator.md).
 */
public record PqValidatorKeys(XmssSigner xmssSigner, VrfTree vrfTree) {

  /** compute_vrf_proof: the RANDAO reveal of the validator's block at {@code slot}. */
  public List<Bytes> computeVrfProof(final UInt64 slot) {
    return vrfTree.computeProof(slot);
  }
}
