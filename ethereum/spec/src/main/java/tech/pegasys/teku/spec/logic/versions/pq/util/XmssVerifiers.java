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

package tech.pegasys.teku.spec.logic.versions.pq.util;

import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.logic.common.statetransition.blockvalidator.BatchSignatureVerifier;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/**
 * Picks the XMSS verifier for a check that Teku's shared code passes a BLS verifier to. A caller
 * that passes a no-op BLS verifier (block replay and production) has its XMSS signatures skipped
 * too; any other caller gets the spec config's XMSS verifier.
 */
public final class XmssVerifiers {

  private XmssVerifiers() {}

  public static XmssSignatureVerifier forBlsVerifier(
      final SpecConfig specConfig, final BLSSignatureVerifier blsSignatureVerifier) {
    if (BLSSignatureVerifier.NOOP.equals(blsSignatureVerifier)
        || BatchSignatureVerifier.NOOP.equals(blsSignatureVerifier)) {
      return XmssSignatureVerifier.NOOP;
    }
    return specConfig.getXmssSignatureVerifier();
  }
}
