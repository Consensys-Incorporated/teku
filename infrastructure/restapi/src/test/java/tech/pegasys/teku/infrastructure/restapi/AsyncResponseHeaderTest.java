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

package tech.pegasys.teku.infrastructure.restapi;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.async.Waiter.waitFor;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_INTERNAL_SERVER_ERROR;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_OK;
import static tech.pegasys.teku.infrastructure.json.types.CoreTypes.STRING_TYPE;
import static tech.pegasys.teku.infrastructure.restapi.endpoints.EndpointMetadata.get;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.restapi.endpoints.AsyncApiResponse;
import tech.pegasys.teku.infrastructure.restapi.endpoints.RestApiEndpoint;
import tech.pegasys.teku.infrastructure.restapi.endpoints.RestApiRequest;

/**
 * Endpoints set response headers from the callbacks that produce their async response. Those
 * callbacks can run after the request has ended, while the connection is already serving the next
 * request, and the headers must not end up on that request's response.
 */
@Timeout(30)
class AsyncResponseHeaderTest {
  private static final int ASYNC_TIMEOUT_MILLIS = 1_000;
  private static final String HEADER_NAME = "X-Endpoint-Header";
  private static final String HEADER_VALUE = "set-by-the-endpoint";

  private final SafeFuture<String> endpointData = new SafeFuture<>();
  private final SafeFuture<Void> endpointStarted = new SafeFuture<>();
  private final SafeFuture<AsyncApiResponse> nextResponse = new SafeFuture<>();
  private final SafeFuture<Void> nextStarted = new SafeFuture<>();
  private RestApi restApi;

  @BeforeEach
  void startRestApi() throws Exception {
    restApi =
        new RestApiBuilder()
            .port(0)
            .asyncTimeoutMillis(ASYNC_TIMEOUT_MILLIS)
            .endpoint(new HeaderSettingEndpoint())
            .endpoint(new NextEndpoint())
            .build();
    waitFor(restApi.start());
  }

  @AfterEach
  void stopRestApi() throws Exception {
    waitFor(restApi.stop());
  }

  @Test
  void shouldNotAddHeaderSetAfterTimeoutToNextResponseOnSameConnection() throws Exception {
    try (final Socket socket = new Socket("localhost", restApi.getListenPort())) {
      sendGet(socket, "/header-setting");
      final RawResponse timedOut = readResponse(socket.getInputStream());
      assertThat(timedOut.status()).isEqualTo(SC_INTERNAL_SERVER_ERROR);
      assertThat(timedOut.headers()).doesNotContainKey(HEADER_NAME);

      // The connection is serving the next request when the first request's data arrives
      sendGet(socket, "/next");
      waitFor(nextStarted);
      endpointData.complete(HEADER_VALUE);
      nextResponse.complete(AsyncApiResponse.respondOk("next"));

      final RawResponse next = readResponse(socket.getInputStream());
      assertThat(next.status()).isEqualTo(SC_OK);
      assertThat(next.body()).isEqualTo("\"next\"");
      assertThat(next.headers()).doesNotContainKey(HEADER_NAME);
    }
  }

  @ParameterizedTest(name = "dataAvailableBeforeRequest={0}")
  @ValueSource(booleans = {false, true})
  void shouldSendHeaderSetByEndpointWithItsAsyncResponse(final boolean dataAvailableBeforeRequest)
      throws Exception {
    if (dataAvailableBeforeRequest) {
      // The endpoint's callback then runs on the server thread, before respondAsync is called
      endpointData.complete(HEADER_VALUE);
    }
    try (final Socket socket = new Socket("localhost", restApi.getListenPort())) {
      sendGet(socket, "/header-setting");
      if (!dataAvailableBeforeRequest) {
        waitFor(endpointStarted);
        // Completed from another thread, as storage would
        Thread.ofPlatform().start(() -> endpointData.complete(HEADER_VALUE));
      }

      final RawResponse response = readResponse(socket.getInputStream());
      assertThat(response.status()).isEqualTo(SC_OK);
      assertThat(response.body()).isEqualTo("\"" + HEADER_VALUE + "\"");
      assertThat(response.headers()).containsEntry(HEADER_NAME, HEADER_VALUE);
    }
  }

  private static void sendGet(final Socket socket, final String path) throws IOException {
    final OutputStream out = socket.getOutputStream();
    out.write(
        ("GET " + path + " HTTP/1.1\r\nHost: localhost\r\nAccept: application/json\r\n\r\n")
            .getBytes(US_ASCII));
    out.flush();
  }

  private static RawResponse readResponse(final InputStream in) throws IOException {
    final String statusLine = readLine(in);
    final int status = Integer.parseInt(statusLine.substring(9, 12));
    final Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    for (String line = readLine(in); !line.isEmpty(); line = readLine(in)) {
      final int separator = line.indexOf(':');
      headers.put(line.substring(0, separator).trim(), line.substring(separator + 1).trim());
    }
    final byte[] body;
    if ("chunked".equalsIgnoreCase(headers.get("Transfer-Encoding"))) {
      final ByteArrayOutputStream chunks = new ByteArrayOutputStream();
      for (int size = Integer.parseInt(readLine(in), 16); size > 0; ) {
        chunks.write(in.readNBytes(size));
        readLine(in);
        size = Integer.parseInt(readLine(in), 16);
      }
      readLine(in);
      body = chunks.toByteArray();
    } else {
      body = in.readNBytes(Integer.parseInt(headers.getOrDefault("Content-Length", "0")));
    }
    return new RawResponse(status, headers, new String(body, UTF_8));
  }

  private static String readLine(final InputStream in) throws IOException {
    final ByteArrayOutputStream line = new ByteArrayOutputStream();
    for (int b = in.read(); b != '\n'; b = in.read()) {
      if (b == -1) {
        throw new IOException("Connection closed");
      }
      if (b != '\r') {
        line.write(b);
      }
    }
    return line.toString(US_ASCII);
  }

  private record RawResponse(int status, Map<String, String> headers, String body) {}

  /** Sets a header from the callback producing its response, as GetState does. */
  private class HeaderSettingEndpoint extends RestApiEndpoint {
    private HeaderSettingEndpoint() {
      super(
          get("/header-setting")
              .operationId("headerSetting")
              .summary("Header setting")
              .description("Sets a header once its data is available")
              .response(SC_OK, "Success", STRING_TYPE)
              .build());
    }

    @Override
    public void handleRequest(final RestApiRequest request) {
      request.respondAsync(
          endpointData.thenApply(
              value -> {
                request.header(HEADER_NAME, value);
                return AsyncApiResponse.respondOk(value);
              }));
      endpointStarted.complete(null);
    }
  }

  private class NextEndpoint extends RestApiEndpoint {
    private NextEndpoint() {
      super(
          get("/next")
              .operationId("next")
              .summary("Next")
              .description("Responds when the test completes its response")
              .response(SC_OK, "Success", STRING_TYPE)
              .build());
    }

    @Override
    public void handleRequest(final RestApiRequest request) {
      request.respondAsync(nextResponse);
      nextStarted.complete(null);
    }
  }
}
