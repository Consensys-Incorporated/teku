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

package tech.pegasys.teku.spec.datastructures.epbs.versions.heze;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ZERO;
import static tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadFields.INCLUSION_LIST_BITS;

import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigHeze;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBidSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class ExecutionPayloadBidSchemaHezeTest {

  @Test
  void shouldBoundHezeSignedBidsIncludingOmissionClaimsRoot() {
    final Spec spec = TestSpecFactory.createMinimalHeze();
    final SchemaDefinitionsHeze schemas =
        SchemaDefinitionsHeze.required(spec.atSlot(ZERO).getSchemaDefinitions());

    assertThat(
            schemas.getSignedExecutionPayloadBidSchema().getNetworkSszLengthBounds().getMaxBytes())
        .isEqualTo(196966);
  }

  @Test
  void shouldInitializeAndPreserveOmissionClaimsCommitmentsWhenCopyingBids() {
    final Spec spec = TestSpecFactory.createMinimalHeze();
    final DataStructureUtil data = new DataStructureUtil(spec);
    final SchemaDefinitionsHeze schemas =
        SchemaDefinitionsHeze.required(spec.atSlot(ZERO).getSchemaDefinitions());
    final ExecutionPayloadBidSchemaHeze schema = schemas.getExecutionPayloadBidSchema();
    final ExecutionPayloadBidHeze bid = (ExecutionPayloadBidHeze) data.randomExecutionPayloadBid();
    final Bytes32 emptyRoot = schemas.getOmissionClaimsSchema().getDefault().hashTreeRoot();

    assertThat(bid.getOmissionClaimsRoot()).isEqualTo(emptyRoot).isNotEqualTo(Bytes32.ZERO);
    assertThat(schema.createFromExecutionPayloadBid(bid)).isEqualTo(bid);
    final ExecutionPayloadBidHeze withClaims =
        schema.createLocalSelfBuiltBid(
            data.randomBytes32(),
            data.randomSlot(),
            data.randomExecutionPayload(),
            bid.getBlobKzgCommitments(),
            data.randomBytes32(),
            schema.getInclusionListBitsSchema().ofBits(1),
            data.randomBytes32());
    assertThat(schema.createFromExecutionPayloadBid(withClaims)).isEqualTo(withClaims);
    assertThat(
            schema
                .createLocalSelfBuiltBid(
                    data.randomBytes32(),
                    data.randomSlot(),
                    data.randomExecutionPayload(),
                    bid.getBlobKzgCommitments(),
                    data.randomBytes32(),
                    schema.getInclusionListBitsSchema().ofBits())
                .getOmissionClaimsRoot())
        .isEqualTo(emptyRoot);
  }

  @Test
  void shouldAppendAndRoundTripOmissionClaimsCommitment() {
    final Spec spec = TestSpecFactory.createMinimalHeze();
    final DataStructureUtil data = new DataStructureUtil(spec);
    final SchemaDefinitionsHeze schemas =
        SchemaDefinitionsHeze.required(spec.atSlot(ZERO).getSchemaDefinitions());
    final ExecutionPayloadBidSchemaHeze schema = schemas.getExecutionPayloadBidSchema();
    final Bytes32 root = data.randomBytes32();
    final ExecutionPayloadBidHeze bid =
        schema.createLocalSelfBuiltBid(
            data.randomBytes32(),
            data.randomSlot(),
            data.randomExecutionPayload(),
            data.randomBlobKzgCommitments(schema.getBlobKzgCommitmentsSchema()),
            data.randomBytes32(),
            schema.getInclusionListBitsSchema().ofBits(1),
            root);

    assertThat(schema.getFieldIndex("omission_claims_root")).isEqualTo(13);
    assertThat(schema.sszDeserialize(bid.sszSerialize()).getOmissionClaimsRoot()).isEqualTo(root);
    assertThat(schema.sszDeserialize(bid.sszSerialize())).isEqualTo(bid);
  }

  @Test
  void gloasSchemaDoesNotIncludeInclusionListBits() {
    final Spec spec = TestSpecFactory.createMinimalGloas();
    final ExecutionPayloadBidSchema<? extends ExecutionPayloadBid> schema =
        SchemaDefinitionsGloas.required(spec.atSlot(ZERO).getSchemaDefinitions())
            .getExecutionPayloadBidSchema();

    assertThat(schema).isNotInstanceOf(ExecutionPayloadBidSchemaHeze.class);
    assertThat(schema.getFieldIndex(INCLUSION_LIST_BITS)).isEqualTo(-1);
  }

  @Test
  void hezeSchemaIncludesInclusionListBits() {
    final Spec spec = TestSpecFactory.createMinimalHeze();
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final SchemaDefinitionsHeze schemaDefinitions =
        SchemaDefinitionsHeze.required(spec.atSlot(ZERO).getSchemaDefinitions());
    final ExecutionPayloadBidSchemaHeze schema = schemaDefinitions.getExecutionPayloadBidSchema();
    final SpecConfigHeze specConfigHeze = SpecConfigHeze.required(spec.atSlot(ZERO).getConfig());

    final ExecutionPayloadBid bid =
        schema.createLocalSelfBuiltBid(
            dataStructureUtil.randomBytes32(),
            dataStructureUtil.randomSlot(),
            dataStructureUtil.randomExecutionPayload(),
            dataStructureUtil.randomBlobKzgCommitments(schema.getBlobKzgCommitmentsSchema()),
            dataStructureUtil.randomBytes32(),
            schema.getInclusionListBitsSchema().ofBits(0, 2));

    assertThat(schema).isInstanceOf(ExecutionPayloadBidSchemaHeze.class);
    assertThat(schema.getFieldIndex(INCLUSION_LIST_BITS)).isEqualTo(12);
    assertThat(bid).isInstanceOf(ExecutionPayloadBidHeze.class);
    assertThat(((ExecutionPayloadBidHeze) bid).getInclusionListBits())
        .hasSize(specConfigHeze.getInclusionListCommitteeSize());
    assertThat(((ExecutionPayloadBidHeze) bid).getInclusionListBits().streamAllSetBits().toArray())
        .containsExactly(0, 2);
  }
}
