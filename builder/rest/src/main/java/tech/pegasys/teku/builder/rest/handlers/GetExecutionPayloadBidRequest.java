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

package tech.pegasys.teku.builder.rest.handlers;

import static tech.pegasys.teku.builder.rest.BuilderApiMethod.GET_EXECUTION_PAYLOAD_BID;
import static tech.pegasys.teku.ethereum.json.types.SharedApiTypes.withDataWrapper;
import static tech.pegasys.teku.infrastructure.http.RestApiConstants.HEADER_ACCEPT;
import static tech.pegasys.teku.infrastructure.http.RestApiConstants.HEADER_CONSENSUS_VERSION;
import static tech.pegasys.teku.spec.config.Constants.BUILDER_PROPOSAL_DELAY_TOLERANCE_GLOAS;

import java.util.Map;
import java.util.Optional;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.builder.rest.ResponseHandler;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.http.ContentTypes;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.builder.versions.gloas.SignedBuilderRequestAuth;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.schemas.ApiSchemas;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;

public class GetExecutionPayloadBidRequest extends AbstractBuilderRequest {

  private final Spec spec;

  private static final String SENT_TIME_HEADER = "Date-Milliseconds";
  private static final String REQUEST_TIMEOUT_HEADER = "X-Timeout-Ms";

  public GetExecutionPayloadBidRequest(
      final Spec spec,
      final HttpUrl baseEndpoint,
      final OkHttpClient httpClient,
      final AsyncRunner asyncRunner) {
    // A derived client scoped to bid requests only, still sharing the underlying
    // dispatcher/connection pool with other builder requests. An interceptor is used so the
    // "Date-Milliseconds" timestamp lines up with when the call's timeout starts counting.
    super(
        baseEndpoint,
        httpClient.newBuilder().addInterceptor(createRequestInterceptor()).build(),
        asyncRunner);
    this.spec = spec;
  }

  private static Interceptor createRequestInterceptor() {
    return chain ->
        chain.proceed(
            chain
                .request()
                .newBuilder()
                .header(SENT_TIME_HEADER, String.valueOf(System.currentTimeMillis()))
                .build());
  }

  public SafeFuture<Optional<SignedExecutionPayloadBid>> submit(
      final UInt64 slot,
      final Bytes32 parentHash,
      final Bytes32 parentRoot,
      final BLSPublicKey proposerPubkey,
      final SignedBuilderRequestAuth auth) {

    final Map<String, String> urlParams =
        Map.of(
            "slot", slot.toString(),
            "parent_hash", parentHash.toHexString(),
            "parent_root", parentRoot.toHexString(),
            "proposer_pubkey", proposerPubkey.toString());

    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(spec.atSlot(slot).getSchemaDefinitions());

    final ResponseHandler<SignedExecutionPayloadBid> responseHandler =
        new ResponseHandler<>(
            withDataWrapper(schemaDefinitions.getSignedExecutionPayloadBidSchema()));

    final Map<String, String> headers =
        Map.of(
            HEADER_ACCEPT,
            ContentTypes.JSON,
            HEADER_CONSENSUS_VERSION,
            spec.atSlot(slot).getMilestone().lowerCaseName(),
            REQUEST_TIMEOUT_HEADER,
            String.valueOf(BUILDER_PROPOSAL_DELAY_TOLERANCE_GLOAS.toMillis()));

    return postJson(
        GET_EXECUTION_PAYLOAD_BID,
        urlParams,
        headers,
        auth,
        ApiSchemas.SIGNED_BUILDER_REQUEST_AUTH_SCHEMA.getJsonTypeDefinition(),
        responseHandler,
        Optional.of(BUILDER_PROPOSAL_DELAY_TOLERANCE_GLOAS));
  }
}
