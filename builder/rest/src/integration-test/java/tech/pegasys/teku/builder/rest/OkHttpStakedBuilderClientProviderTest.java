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

package tech.pegasys.teku.builder.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static tech.pegasys.teku.infrastructure.async.Waiter.waitFor;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_ACCEPTED;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_INTERNAL_SERVER_ERROR;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_OK;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.zip.GZIPOutputStream;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class OkHttpStakedBuilderClientProviderTest {

  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

  private final OkHttpStakedBuilderClientProvider provider =
      new OkHttpStakedBuilderClientProvider(spec, new StubAsyncRunner(), true);

  private final MockWebServer mockWebServer = new MockWebServer();

  @AfterEach
  void afterEach() throws IOException {
    mockWebServer.shutdown();
  }

  @Test
  void returnsSameInstanceForSameUrl() {
    final StakedBuilderClient client1 = provider.getClient("http://example.com");
    final StakedBuilderClient client2 = provider.getClient("http://example.com");

    assertThat(client1).isSameAs(client2);
  }

  @Test
  void returnsDifferentInstancesForDifferentUrls() {
    final StakedBuilderClient client1 = provider.getClient("http://example.com");
    final StakedBuilderClient client2 = provider.getClient("http://example.com/other");

    assertThat(client1).isNotSameAs(client2);
  }

  @Test
  void sameHostDifferentPathCreatesDifferentClients() {
    final StakedBuilderClient client1 = provider.getClient("http://example.com/path1");
    final StakedBuilderClient client2 = provider.getClient("http://example.com/path2");

    assertThat(client1).isNotSameAs(client2);
  }

  @Test
  void setsUserAgentHeader() throws Exception {
    assertThat(sendBuilderPreferencesAndGetUserAgent(provider))
        .isEqualTo(OkHttpStakedBuilderClientProvider.USER_AGENT_HEADER_VALUE)
        .startsWith("teku/v");
  }

  @Test
  void doesNotSetUserAgentHeaderWhenDisabled() throws Exception {
    final OkHttpStakedBuilderClientProvider providerWithoutUserAgent =
        new OkHttpStakedBuilderClientProvider(spec, new StubAsyncRunner(), false);

    assertThat(sendBuilderPreferencesAndGetUserAgent(providerWithoutUserAgent))
        .doesNotStartWith("teku/");
  }

  @Test
  void sendsRequestsToBuildersOnTheSameHostAtOnce() throws Exception {
    // Bids are requested from every builder at once and time out 1 s after being queued, so the
    // requests to builders sharing a host must not wait for each other. All builder requests share
    // one dispatcher, so this uses requests without the 1 s timeout, which a slow test run could
    // hit.
    // 6 is more than OkHttp's default limit of 5 requests per host.
    final int builderCount = 6;
    final CountDownLatch allRequestsReceived = new CountDownLatch(builderCount);
    mockWebServer.setDispatcher(
        new Dispatcher() {
          @Override
          public MockResponse dispatch(final RecordedRequest request) throws InterruptedException {
            allRequestsReceived.countDown();
            // Answer only once every request has arrived
            final boolean allReceived = allRequestsReceived.await(5, TimeUnit.SECONDS);
            return new MockResponse()
                .setResponseCode(allReceived ? SC_OK : SC_INTERNAL_SERVER_ERROR);
          }
        });
    mockWebServer.start();

    final List<SafeFuture<Void>> responses =
        IntStream.range(0, builderCount)
            .mapToObj(i -> provider.getClient(mockWebServer.url("/builder" + i).toString()))
            .map(
                client ->
                    client.submitBuilderPreferences(
                        dataStructureUtil.randomPublicKey(),
                        dataStructureUtil.randomBuilderPreferencesRequest()))
            .toList();

    for (final SafeFuture<Void> response : responses) {
      waitFor(response);
    }
    assertThat(allRequestsReceived.getCount()).isZero();
  }

  @Test
  void rejectsBidResponseThatInflatesBeyondTheSizeLimit() throws IOException {
    // A small gzip body of JSON whitespace that inflates past the limit, so the parser keeps
    // reading until the limit is hit
    final int inflatedSize =
        OkHttpStakedBuilderClientProvider.MAX_RESPONSE_SIZE_MEGABYTES * 1_000_000 + 1;
    final ByteArrayOutputStream compressed = new ByteArrayOutputStream();
    try (final GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
      gzip.write(" ".repeat(inflatedSize).getBytes(StandardCharsets.UTF_8));
    }
    mockWebServer.enqueue(
        new MockResponse()
            .setResponseCode(SC_OK)
            .setHeader("Content-Type", "application/json")
            .setHeader("Content-Encoding", "gzip")
            .setBody(new Buffer().write(compressed.toByteArray())));
    mockWebServer.start();

    final StakedBuilderClient client = provider.getClient(mockWebServer.url("/").toString());

    assertThatThrownBy(
            () ->
                waitFor(
                    client.getExecutionPayloadBid(
                        UInt64.ONE,
                        dataStructureUtil.randomBytes32(),
                        dataStructureUtil.randomBytes32(),
                        dataStructureUtil.randomPublicKey(),
                        dataStructureUtil.randomSignedBuilderRequestAuth())))
        .rootCause()
        .hasMessageContaining("Builder API response exceeds 1 MB");
  }

  private String sendBuilderPreferencesAndGetUserAgent(
      final OkHttpStakedBuilderClientProvider builderClientProvider) throws Exception {
    mockWebServer.enqueue(new MockResponse().setResponseCode(SC_ACCEPTED));
    mockWebServer.start();

    waitFor(
        builderClientProvider
            .getClient(mockWebServer.url("/").toString())
            .submitBuilderPreferences(
                dataStructureUtil.randomPublicKey(),
                dataStructureUtil.randomBuilderPreferencesRequest()));

    return mockWebServer.takeRequest().getHeader("User-Agent");
  }
}
