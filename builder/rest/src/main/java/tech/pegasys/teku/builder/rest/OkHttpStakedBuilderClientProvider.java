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

import static tech.pegasys.teku.spec.config.Constants.BUILDER_CALL_TIMEOUT;

import java.util.concurrent.TimeUnit;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.collections.cache.LRUCache;
import tech.pegasys.teku.infrastructure.http.ResponseSizeLimitInterceptor;
import tech.pegasys.teku.infrastructure.version.VersionProvider;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.builder.versions.gloas.BuilderConfigSchema;

public class OkHttpStakedBuilderClientProvider implements StakedBuilderClientProvider {

  // Builders return small JSON bids, so this leaves plenty of headroom while stopping a builder
  // from making us buffer an arbitrarily large (e.g. gzip-inflated) response
  static final int MAX_RESPONSE_SIZE_MEGABYTES = 1;

  static final String USER_AGENT_HEADER_VALUE =
      VersionProvider.CLIENT_IDENTITY + "/" + VersionProvider.IMPLEMENTATION_VERSION;

  private final Spec spec;
  private final AsyncRunner asyncRunner;

  private final OkHttpClient okHttpClient;
  private final LRUCache<String, StakedBuilderClient> clients =
      // reuse MAX_BUILDER_ENTRIES for the clients cache capacity
      LRUCache.create((int) BuilderConfigSchema.MAX_BUILDER_ENTRIES);

  /**
   * @param asyncRunner times out the bid requests, so what follows a timeout (bid validation and,
   *     for the last bid, block production) doesn't run on the JDK's shared timeout thread
   * @param setUserAgentHeader sends {@code teku/v<version>} as the User-Agent of every builder
   *     request
   */
  public OkHttpStakedBuilderClientProvider(
      final Spec spec, final AsyncRunner asyncRunner, final boolean setUserAgentHeader) {
    this.spec = spec;
    this.asyncRunner = asyncRunner;
    this.okHttpClient = createOkHttpClient(setUserAgentHeader);
  }

  private static OkHttpClient createOkHttpClient(final boolean setUserAgentHeader) {
    final OkHttpClient.Builder builder =
        new OkHttpClient.Builder()
            // Default pool (5 connections, 5-min keep-alive) is too small and short-lived:
            // connections
            // expire mid-epoch (~6.4 min), forcing TCP/TLS re-handshakes during posting. Size the
            // pool to one connection per known builder with a keep-alive that outlasts an epoch.
            .connectionPool(
                new ConnectionPool(
                    (int) BuilderConfigSchema.MAX_BUILDER_ENTRIES, 10, TimeUnit.MINUTES))
            .callTimeout(BUILDER_CALL_TIMEOUT)
            .dispatcher(createDispatcher());
    ResponseSizeLimitInterceptor.addTo(builder, MAX_RESPONSE_SIZE_MEGABYTES, "Builder API");
    if (setUserAgentHeader) {
      builder.addInterceptor(
          chain ->
              chain.proceed(
                  chain
                      .request()
                      .newBuilder()
                      .header("User-Agent", USER_AGENT_HEADER_VALUE)
                      .build()));
    }
    return builder.build();
  }

  private static Dispatcher createDispatcher() {
    // Bids are requested from every builder at once and time out a fixed time after being queued.
    // The default limit of 5 requests per host would queue the requests to builders that share a
    // host, so they would time out before being sent.
    final Dispatcher dispatcher = new Dispatcher();
    dispatcher.setMaxRequests(
        Math.max(dispatcher.getMaxRequests(), (int) BuilderConfigSchema.MAX_BUILDER_ENTRIES));
    dispatcher.setMaxRequestsPerHost((int) BuilderConfigSchema.MAX_BUILDER_ENTRIES);
    return dispatcher;
  }

  @Override
  public StakedBuilderClient getClient(final String url) {
    return clients.get(
        url,
        __ ->
            new OkHttpStakedBuilderClient(
                spec,
                // Trailing slash required so HttpUrl.resolve appends the API path rather than
                // replacing the last segment of the base URL.
                HttpUrl.get(url.endsWith("/") ? url : url + "/"),
                okHttpClient,
                asyncRunner));
  }
}
