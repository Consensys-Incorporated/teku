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

package tech.pegasys.teku.storage.server.kvstore.serialization;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedBlindedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;

@TestSpecContext(milestone = {SpecMilestone.GLOAS, SpecMilestone.HEZE})
class SignedBlindedExecutionPayloadEnvelopeSerializerTest {

  @TestTemplate
  void shouldPreserveClaimsAndSigningRootThroughStorage(final SpecContext context) {
    final SignedExecutionPayloadEnvelope envelope =
        context.getDataStructureUtil().randomSignedExecutionPayloadEnvelope(1);
    final SignedBlindedExecutionPayloadEnvelope blinded = envelope.blind(context.getSpec());
    final SignedBlindedExecutionPayloadEnvelopeSerializer serializer =
        new SignedBlindedExecutionPayloadEnvelopeSerializer(context.getSpec());

    final SignedBlindedExecutionPayloadEnvelope restored =
        serializer.deserialize(serializer.serialize(blinded));

    assertThat(restored).isEqualTo(blinded);
    assertThat(restored.hashTreeRoot()).isEqualTo(envelope.hashTreeRoot());
    assertThat(restored.getMessage().getOmissionClaims())
        .isEqualTo(envelope.getMessage().getOmissionClaims());
    assertThat(
            restored.unblind(
                SchemaDefinitionsGloas.required(
                    context.getSpec().atSlot(envelope.getSlot()).getSchemaDefinitions()),
                envelope.getMessage().getPayload()))
        .isEqualTo(envelope);
    if (context.getSpecMilestone() == SpecMilestone.HEZE) {
      assertThat(restored.getMessage().getOmissionClaims())
          .hasValueSatisfying(claims -> assertThat(claims).isNotEmpty());
    }
  }
}
