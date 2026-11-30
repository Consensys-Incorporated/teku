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

package tech.pegasys.teku.spec.datastructures.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.spec.SpecMilestone.HEZE;

import java.util.ArrayList;
import java.util.List;
import org.apache.tuweni.units.bigints.UInt256;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecContext;
import tech.pegasys.teku.spec.TestSpecInvocationContextProvider.SpecContext;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaim;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaimSchema;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

@TestSpecContext(milestone = HEZE)
class InclusionListPayloadDataTest {
  private DataStructureUtil dataStructureUtil;
  private SchemaDefinitionsHeze schemas;
  private SszList<OmissionClaim> claims;

  @BeforeEach
  void setUp(final SpecContext context) {
    dataStructureUtil = context.getDataStructureUtil();
    schemas = SchemaDefinitionsHeze.required(context.getSpec().getGenesisSchemaDefinitions());
    claims =
        schemas
            .getOmissionClaimsSchema()
            .of(new OmissionClaimSchema().create(dataStructureUtil.randomBytes32(), UInt64.ONE));
  }

  @TestTemplate
  void requestShouldSnapshotListPositionsAndKeepClaimsUnchanged() {
    final Transaction transaction =
        schemas
            .getInclusionListSchema()
            .getTransactionSchema()
            .fromBytes(dataStructureUtil.randomBytes(4));
    final List<Transaction> transactions = new ArrayList<>(List.of(transaction, transaction));
    final List<List<Transaction>> lists =
        new ArrayList<>(List.of(transactions, List.of(), transactions));
    final NewPayloadRequest request =
        new NewPayloadRequest(
            dataStructureUtil.randomExecutionPayload(),
            List.of(),
            dataStructureUtil.randomBytes32(),
            List.of(),
            lists,
            claims);

    transactions.clear();
    lists.clear();

    assertThat(request.getInclusionLists())
        .contains(
            List.of(
                List.of(transaction, transaction), List.of(), List.of(transaction, transaction)));
    assertThat(request.getOmissionClaims()).containsSame(claims);
  }

  @TestTemplate
  void responseShouldDistinguishAbsentEmptyAndNonemptyClaims() {
    final ExecutionPayload payload = dataStructureUtil.randomExecutionPayload();
    final BlobsBundle blobs = dataStructureUtil.randomBlobsBundle(0);
    final ExecutionRequests requests = schemas.getExecutionRequestsSchema().getDefault();
    final GetPayloadResponse withoutClaims =
        new GetPayloadResponse(payload, UInt256.ZERO, blobs, false, requests);
    final GetPayloadResponse emptyClaims =
        new GetPayloadResponse(
            payload,
            UInt256.ZERO,
            blobs,
            false,
            requests,
            schemas.getOmissionClaimsSchema().getDefault());
    final GetPayloadResponse withClaims =
        new GetPayloadResponse(payload, UInt256.ZERO, blobs, false, requests, claims);

    assertThat(withoutClaims.getOmissionClaims()).isEmpty();
    assertThat(withClaims.getOmissionClaims()).containsSame(claims);
    assertThat(emptyClaims).isNotEqualTo(withoutClaims).isNotEqualTo(withClaims);
    assertThat(withClaims)
        .isEqualTo(new GetPayloadResponse(payload, UInt256.ZERO, blobs, false, requests, claims));
  }
}
