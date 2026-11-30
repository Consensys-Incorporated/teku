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

package tech.pegasys.teku.networking.eth2.gossip.encoding;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.infrastructure.bytes.Bytes4;
import tech.pegasys.teku.networking.eth2.gossip.topics.GossipTopics;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;

@TestSpecContext(milestone = {SpecMilestone.GLOAS, SpecMilestone.HEZE})
class ExecutionPayloadGossipEncodingTest {

  @TestTemplate
  void shouldPreserveEnvelopeAndClaimsThroughGossip(final SpecContext context)
      throws DecodingException {
    final SignedExecutionPayloadEnvelope envelope =
        context.getDataStructureUtil().randomSignedExecutionPayloadEnvelope(1);
    final GossipEncoding encoding = GossipEncoding.SSZ_SNAPPY;
    final String topic =
        GossipTopics.getTopic(Bytes4.fromHexStringLenient("0x01"), "execution_payload", encoding);
    final Bytes encoded = encoding.encode(envelope);

    final SignedExecutionPayloadEnvelope decoded =
        encoding.decodeMessage(
            encoding
                .createPreparedGossipMessageFactory(__ -> Optional.of(context.getSpecMilestone()))
                .create(
                    topic,
                    encoded,
                    envelope.getSchema(),
                    context.getSpec().getNetworkingConfig(),
                    Optional.empty()),
            envelope.getSchema());

    assertThat(decoded).isEqualTo(envelope);
    assertThat(decoded.hashTreeRoot()).isEqualTo(envelope.hashTreeRoot());
    assertThat(decoded.getSlot()).isEqualTo(envelope.getSlot());
    assertThat(decoded.getMessage().getOmissionClaims())
        .isEqualTo(envelope.getMessage().getOmissionClaims());
    if (context.getSpecMilestone() == SpecMilestone.HEZE) {
      assertThat(decoded.getMessage().getOmissionClaims())
          .hasValueSatisfying(claims -> assertThat(claims).isNotEmpty());
    }
  }
}
