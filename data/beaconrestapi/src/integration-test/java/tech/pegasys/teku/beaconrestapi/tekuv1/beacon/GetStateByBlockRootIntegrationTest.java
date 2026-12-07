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

package tech.pegasys.teku.beaconrestapi.tekuv1.beacon;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_NOT_FOUND;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_OK;

import java.io.IOException;
import java.util.Optional;
import okhttp3.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.beaconrestapi.AbstractDataBackedRestAPIIntegrationTest;
import tech.pegasys.teku.beaconrestapi.handlers.tekuv1.beacon.GetStateByBlockRoot;
import tech.pegasys.teku.infrastructure.http.ContentTypes;
import tech.pegasys.teku.spec.SpecMilestone;

public class GetStateByBlockRootIntegrationTest extends AbstractDataBackedRestAPIIntegrationTest {
  private static final String UNKNOWN_BLOCK_ROOT =
      "0xab58630730a1e627fbaef9e8c143d0a340a3da21ebf12bced1b59af5845a28a0";

  @BeforeEach
  public void setup() {
    startRestAPIAtGenesis(SpecMilestone.PHASE0);
  }

  @ParameterizedTest(name = "accept={0}")
  @NullSource
  @ValueSource(strings = {ContentTypes.OCTET_STREAM})
  public void shouldGetStateAsSszByDefault(final String accept) throws IOException {
    try (final Response response = get("head", Optional.ofNullable(accept))) {
      assertThat(response.code()).isEqualTo(SC_OK);
      assertThat(response.header("Content-Type")).startsWith(ContentTypes.OCTET_STREAM);
    }
  }

  // The endpoint's default type is application/octet-stream, which its error responses do not
  // support. They are JSON whatever the request accepts.
  @ParameterizedTest(name = "accept={0}")
  @NullSource
  @ValueSource(strings = {ContentTypes.OCTET_STREAM, ContentTypes.JSON, "text/plain"})
  public void shouldReturnNotFoundAsJsonWhateverTheAcceptHeader(final String accept)
      throws IOException {
    try (final Response response = get(UNKNOWN_BLOCK_ROOT, Optional.ofNullable(accept))) {
      assertThat(response.code()).isEqualTo(SC_NOT_FOUND);
      assertThat(response.header("Content-Type")).startsWith(ContentTypes.JSON);
      assertThat(response.body().string())
          .isEqualTo(
              "{\"code\":404,\"message\":\"State by block root not found: "
                  + UNKNOWN_BLOCK_ROOT
                  + "\"}");
    }
  }

  private Response get(final String blockId, final Optional<String> accept) throws IOException {
    final String path = GetStateByBlockRoot.ROUTE.replace("{block_id}", blockId);
    return accept.isPresent() ? getResponse(path, accept.get()) : getResponse(path);
  }
}
