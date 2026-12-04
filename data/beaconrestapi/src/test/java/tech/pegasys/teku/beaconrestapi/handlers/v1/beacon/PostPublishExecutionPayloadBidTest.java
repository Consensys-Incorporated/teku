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

package tech.pegasys.teku.beaconrestapi.handlers.v1.beacon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.infrastructure.http.RestApiConstants.HEADER_CONSENSUS_VERSION;
import static tech.pegasys.teku.infrastructure.restapi.MetadataTestUtil.getRequestBodyFromMetadata;

import java.io.ByteArrayInputStream;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.api.exceptions.BadRequestException;
import tech.pegasys.teku.beaconrestapi.AbstractMigratedBeaconHandlerTest;
import tech.pegasys.teku.infrastructure.http.ContentTypes;
import tech.pegasys.teku.infrastructure.json.JsonUtil;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;

/** The bid's type follows the consensus version: from PQ, it is XMSS-signed. */
@TestSpecContext(milestone = {SpecMilestone.GLOAS, SpecMilestone.PQ})
class PostPublishExecutionPayloadBidTest extends AbstractMigratedBeaconHandlerTest {

  private String consensusVersion;
  private SignedExecutionPayloadBid bid;

  @BeforeEach
  void setUp(final SpecContext specContext) {
    setSpec(specContext.getSpec());
    setHandler(new PostPublishExecutionPayloadBid(validatorDataProvider, schemaDefinitionCache));
    consensusVersion = specContext.getSpecMilestone().lowerCaseName();
    bid = dataStructureUtil.randomSignedExecutionPayloadBid();
  }

  @TestTemplate
  void shouldReadJsonBid() throws Exception {
    final String json =
        JsonUtil.serialize(
            bid,
            SchemaDefinitionsGloas.required(spec.getGenesisSchemaDefinitions())
                .getSignedExecutionPayloadBidSchema()
                .getJsonTypeDefinition());

    assertThat(
            getRequestBodyFromMetadata(
                handler, Map.of(HEADER_CONSENSUS_VERSION, consensusVersion), json))
        .isEqualTo(bid);
  }

  @TestTemplate
  void shouldReadSszBid() throws Exception {
    final Object requestBody =
        handler
            .getMetadata()
            .getRequestBody(
                new ByteArrayInputStream(bid.sszSerialize().toArrayUnsafe()),
                Map.of(
                    "Content-Type",
                    ContentTypes.OCTET_STREAM,
                    HEADER_CONSENSUS_VERSION,
                    consensusVersion));
    assertThat(requestBody).isEqualTo(bid);
  }

  @TestTemplate
  void shouldRejectSszBidWithoutConsensusVersion() {
    assertThatThrownBy(
            () ->
                handler
                    .getMetadata()
                    .getRequestBody(
                        new ByteArrayInputStream(bid.sszSerialize().toArrayUnsafe()),
                        Map.of("Content-Type", ContentTypes.OCTET_STREAM)))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining(HEADER_CONSENSUS_VERSION);
  }
}
