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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.logic.common.statetransition.blockvalidator.BatchSignatureVerifier;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

class XmssVerifiersTest {

  private final SpecConfig config =
      TestSpecFactory.createMinimalPq().forMilestone(SpecMilestone.IZAR).getConfig();

  @Test
  void checksWithTheConfigsVerifierByDefault() {
    assertThat(config.getXmssSignatureVerifier()).isSameAs(XmssSignatureVerifier.LEAN_XMSS);
    assertThat(XmssVerifiers.forBlsVerifier(config, BLSSignatureVerifier.SIMPLE))
        .isSameAs(XmssSignatureVerifier.LEAN_XMSS);
  }

  @Test
  void skipsTheChecksThatSkipBls() {
    assertThat(XmssVerifiers.forBlsVerifier(config, BLSSignatureVerifier.NOOP))
        .isSameAs(XmssSignatureVerifier.NOOP);
    assertThat(XmssVerifiers.forBlsVerifier(config, BatchSignatureVerifier.NOOP))
        .isSameAs(XmssSignatureVerifier.NOOP);
  }

  @Test
  void usesTheVerifierTheConfigSets() {
    final SpecConfig noopConfig =
        TestSpecFactory.createMinimalPq(
                builder -> builder.xmssSignatureVerifier(XmssSignatureVerifier.NOOP))
            .forMilestone(SpecMilestone.IZAR)
            .getConfig();

    assertThat(XmssVerifiers.forBlsVerifier(noopConfig, BLSSignatureVerifier.SIMPLE))
        .isSameAs(XmssSignatureVerifier.NOOP);
  }
}
