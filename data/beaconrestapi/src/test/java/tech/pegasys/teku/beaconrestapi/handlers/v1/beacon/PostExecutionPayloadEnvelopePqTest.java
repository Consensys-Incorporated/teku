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
import static tech.pegasys.teku.infrastructure.http.RestApiConstants.HEADER_BLOB_DATA_INCLUDED;
import static tech.pegasys.teku.infrastructure.http.RestApiConstants.HEADER_CONSENSUS_VERSION;
import static tech.pegasys.teku.infrastructure.restapi.MetadataTestUtil.getRequestBodyFromMetadata;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.beaconrestapi.AbstractMigratedBeaconHandlerTest;
import tech.pegasys.teku.infrastructure.http.ContentTypes;
import tech.pegasys.teku.infrastructure.json.JsonUtil;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadEnvelopeContents;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

/** From PQ, the envelope is XMSS-signed, so its request body types are PQ's own. */
class PostExecutionPayloadEnvelopePqTest extends AbstractMigratedBeaconHandlerTest {

  private SchemaDefinitionsPq schemaDefinitions;
  private SignedExecutionPayloadEnvelope envelope;
  private SignedExecutionPayloadEnvelopeContents contents;

  @BeforeEach
  void setUp() {
    setSpec(TestSpecFactory.createMinimalPq());
    setHandler(new PostExecutionPayloadEnvelope(validatorDataProvider, schemaDefinitionCache));
    envelope = dataStructureUtil.randomSignedExecutionPayloadEnvelope(1);
    schemaDefinitions = SchemaDefinitionsPq.required(spec.getGenesisSchemaDefinitions());
    contents =
        schemaDefinitions
            .getSignedExecutionPayloadEnvelopeContentsSchema()
            .create(envelope, List.of(), List.of());
  }

  @Test
  void shouldReadPqJsonEnvelope() throws Exception {
    assertThat(
            readJson(
                envelope, schemaDefinitions.getSignedExecutionPayloadEnvelopeSchema(), "false"))
        .isEqualTo(envelope);
  }

  @Test
  void shouldReadPqJsonEnvelopeContents() throws Exception {
    assertThat(
            readJson(
                contents,
                schemaDefinitions.getSignedExecutionPayloadEnvelopeContentsSchema(),
                "true"))
        .isEqualTo(contents);
  }

  @Test
  void shouldReadPqSszEnvelope() throws Exception {
    assertThat(readSsz(envelope, "false")).isEqualTo(envelope);
  }

  @Test
  void shouldReadPqSszEnvelopeContents() throws Exception {
    assertThat(readSsz(contents, "true")).isEqualTo(contents);
  }

  private <T extends SszData> Object readJson(
      final T body, final SszSchema<T> schema, final String blobDataIncluded) throws Exception {
    final String json = JsonUtil.serialize(body, schema.getJsonTypeDefinition());
    return getRequestBodyFromMetadata(
        handler,
        Map.of(HEADER_CONSENSUS_VERSION, "pq", HEADER_BLOB_DATA_INCLUDED, blobDataIncluded),
        json);
  }

  private Object readSsz(final SszData body, final String blobDataIncluded) throws Exception {
    return handler
        .getMetadata()
        .getRequestBody(
            new ByteArrayInputStream(body.sszSerialize().toArrayUnsafe()),
            Map.of(
                "Content-Type",
                ContentTypes.OCTET_STREAM,
                HEADER_CONSENSUS_VERSION,
                "pq",
                HEADER_BLOB_DATA_INCLUDED,
                blobDataIncluded));
  }
}
