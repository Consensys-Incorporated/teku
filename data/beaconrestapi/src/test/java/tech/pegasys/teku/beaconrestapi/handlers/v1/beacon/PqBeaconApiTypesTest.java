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
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_OK;
import static tech.pegasys.teku.infrastructure.http.RestApiConstants.HEADER_CONSENSUS_VERSION;
import static tech.pegasys.teku.infrastructure.restapi.MetadataTestUtil.getRequestBodyFromMetadata;
import static tech.pegasys.teku.infrastructure.restapi.MetadataTestUtil.getResponseStringFromMetadata;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.beaconrestapi.AbstractMigratedBeaconHandlerTest;
import tech.pegasys.teku.beaconrestapi.handlers.v2.beacon.GetAttesterSlashingsV2;
import tech.pegasys.teku.beaconrestapi.handlers.v2.beacon.GetBlockAttestationsV2;
import tech.pegasys.teku.beaconrestapi.handlers.v2.beacon.PostAttesterSlashingV2;
import tech.pegasys.teku.infrastructure.json.JsonUtil;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.metadata.BlockAndMetaData;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.xmss.XmssConstants;

/** The Beacon API's read types on a PQ network (plan M5). */
class PqBeaconApiTypesTest extends AbstractMigratedBeaconHandlerTest {

  private static final int XMSS_SIGNATURE_HEX_LENGTH = 2 + 2 * XmssConstants.SIGNATURE_SIZE;
  private final ObjectMapper objectMapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    setSpec(TestSpecFactory.createMinimalPq());
  }

  @Test
  void blockHeaderCarriesTheProposersXmssSignature() throws Exception {
    setHandler(new GetBlockHeader(chainDataProvider, spec));
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(3);
    assertThat(block.asHeader().isXmssSigned()).isTrue();

    final JsonNode header =
        objectMapper
            .readTree(
                getResponseStringFromMetadata(
                    handler,
                    SC_OK,
                    new BlockAndMetaData(block, SpecMilestone.IZAR, false, true, false)))
            .get("data")
            .get("header");

    assertThat(header.get("message").get("slot").asText()).isEqualTo("3");
    assertThat(header.get("signature").asText())
        .hasSize(XMSS_SIGNATURE_HEX_LENGTH)
        .isEqualTo(block.getXmssSignature().toBytes().toHexString());
  }

  @Test
  void proposerSlashingsAreOfXmssSignedHeaders() throws Exception {
    setHandler(new GetProposerSlashings(nodeDataProvider, spec));
    final ProposerSlashing slashing = dataStructureUtil.randomProposerSlashing();
    assertThat(slashing.getSchema()).isSameAs(ProposerSlashing.SSZ_SCHEMA_PQ);

    final JsonNode data =
        objectMapper.readTree(getResponseStringFromMetadata(handler, SC_OK, List.of(slashing)));

    assertThat(data.get("data").get(0).get("signed_header_1").get("signature").asText())
        .hasSize(XMSS_SIGNATURE_HEX_LENGTH);
  }

  @Test
  void acceptsAProposerSlashingOfXmssSignedHeaders() throws Exception {
    setHandler(new PostProposerSlashing(nodeDataProvider, spec));
    final ProposerSlashing slashing = dataStructureUtil.randomProposerSlashing();

    final Object parsed =
        getRequestBodyFromMetadata(
            handler,
            JsonUtil.serialize(slashing, ProposerSlashing.SSZ_SCHEMA_PQ.getJsonTypeDefinition()));

    assertThat(parsed).isEqualTo(slashing);
  }

  @Test
  void attesterSlashingsAreOfXmssSignedIndexedAttestations() throws Exception {
    setHandler(new GetAttesterSlashingsV2(nodeDataProvider, schemaDefinitionCache));
    final AttesterSlashing slashing = dataStructureUtil.randomAttesterSlashing();

    final JsonNode data =
        objectMapper
            .readTree(
                getResponseStringFromMetadata(handler, SC_OK, withMetaData(List.of(slashing))))
            .get("data")
            .get(0);

    final JsonNode signatures = data.get("attestation_1").get("signature");
    assertThat(signatures.size())
        .isEqualTo(slashing.getAttestation1().getAttestingIndices().size());
    assertThat(signatures.get(0).asText()).hasSize(XMSS_SIGNATURE_HEX_LENGTH);
    assertThat(data)
        .isEqualTo(
            objectMapper.readTree(
                JsonUtil.serialize(slashing, slashing.getSchema().getJsonTypeDefinition())));
  }

  @Test
  void acceptsAnAttesterSlashingOfXmssSignedIndexedAttestations() throws Exception {
    setHandler(new PostAttesterSlashingV2(nodeDataProvider, schemaDefinitionCache));
    final AttesterSlashing slashing = dataStructureUtil.randomAttesterSlashing();

    final Object parsed =
        getRequestBodyFromMetadata(
            handler,
            Map.of(HEADER_CONSENSUS_VERSION, SpecMilestone.IZAR.lowerCaseName()),
            JsonUtil.serialize(slashing, slashing.getSchema().getJsonTypeDefinition()));

    assertThat(parsed).isEqualTo(slashing);
  }

  @Test
  void blockAttestationsCarryOneXmssSignaturePerAttester() throws Exception {
    setHandler(new GetBlockAttestationsV2(chainDataProvider, schemaDefinitionCache));
    final Attestation attestation = dataStructureUtil.randomAttestation();
    assertThat(attestation).isInstanceOf(AttestationPq.class);

    final JsonNode data =
        objectMapper
            .readTree(
                getResponseStringFromMetadata(
                    handler, SC_OK, withMetaData(List.<Attestation>of(attestation))))
            .get("data")
            .get(0);

    // XMSSSignatures: one per attester, not an aggregate
    assertThat(data.get("signature").isArray()).isTrue();
    assertThat(data.get("signature").size())
        .isEqualTo(attestation.getAggregationBits().getBitCount());
    assertThat(data.get("signature").get(0).asText()).hasSize(XMSS_SIGNATURE_HEX_LENGTH);
    assertThat(data)
        .isEqualTo(
            objectMapper.readTree(
                JsonUtil.serialize(
                    attestation,
                    spec.getGenesisSchemaDefinitions()
                        .getAttestationSchema()
                        .getJsonTypeDefinition())));
  }
}
