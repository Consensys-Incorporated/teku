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

package tech.pegasys.teku.infrastructure.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;

/**
 * Exercises the SDK's OTLP/HTTP exporter and sender, with the acknowledgement-reading wrapper,
 * against a loopback receiver.
 */
class OtlpHttpLoopbackTest {

  private static final TelemetryEventFamily FAMILY =
      new TelemetryEventFamily("test", "test.context", Set.of("test.context", "test.a"));
  // partial_success { rejected_log_records: 1, error_message: "x" }
  private static final String REJECTED_ONE = "0a050801120178";

  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final ConcurrentLinkedQueue<Request> requests = new ConcurrentLinkedQueue<>();
  private volatile Responder responder = () -> new Reply(200, "");
  private HttpServer server;
  private OtlpTelemetryEvents events;

  private record Request(String path, String contentType, String encoding, String auth) {}

  private record Reply(int status, String hexBody) {
    byte[] body() {
      return HexFormat.of().parseHex(hexBody);
    }
  }

  private interface Responder {
    Reply reply();
  }

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", this::handle);
    server.start();
    final OtlpLogsSettings settings =
        OtlpLogsSettings.parse(
            Map.of(
                    "OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf",
                    "OTEL_EXPORTER_OTLP_ENDPOINT",
                        "http://127.0.0.1:" + server.getAddress().getPort(),
                    "OTEL_EXPORTER_OTLP_COMPRESSION", "gzip",
                    "OTEL_EXPORTER_OTLP_HEADERS", "authorization=Bearer%20t",
                    "OTEL_RESOURCE_ATTRIBUTES", "eth.node.id=node-a")
                ::get,
            "teku-bn");
    events =
        new OtlpTelemetryEvents(
            List.of(FAMILY),
            settings.createExporter(
                OtlpAcknowledgements.componentLoader(getClass().getClassLoader())),
            settings.resourceAttributes(),
            "11111111-1111-4111-8111-111111111111",
            metricsSystem,
            64,
            Duration.ofSeconds(5),
            Duration.ofSeconds(5));
  }

  @AfterEach
  void tearDown() {
    events.close();
    server.stop(0);
  }

  private void handle(final HttpExchange exchange) throws IOException {
    exchange.getRequestBody().readAllBytes();
    final Reply reply = responder.reply();
    exchange.getResponseHeaders().add("Content-Type", "application/x-protobuf");
    exchange.sendResponseHeaders(
        reply.status(), reply.body().length == 0 ? -1 : reply.body().length);
    exchange.getResponseBody().write(reply.body());
    exchange.close();
    // Recorded once answered, so a test changing the responder afterwards affects later requests
    requests.add(
        new Request(
            exchange.getRequestURI().getPath(),
            exchange.getRequestHeaders().getFirst("Content-Type"),
            exchange.getRequestHeaders().getFirst("Content-Encoding"),
            exchange.getRequestHeaders().getFirst("Authorization")));
  }

  @Test
  void shouldCountPartialSuccessFromCollectorResponse() throws InterruptedException {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    awaitRequests(1);
    responder = () -> new Reply(200, REJECTED_ONE);
    IntStream.range(0, 3).forEach(i -> events.emit(TelemetryEvent.of("test.a", 2L, Map.of())));
    events.flush().join(5, TimeUnit.SECONDS);

    assertThat(requests)
        .allSatisfy(
            request -> {
              assertThat(request.path()).isEqualTo("/v1/logs");
              assertThat(request.contentType()).isEqualTo("application/x-protobuf");
              assertThat(request.encoding()).isEqualTo("gzip");
              assertThat(request.auth()).isEqualTo("Bearer t");
            });
    assertThat(dropped("test.a", "export_rejected")).isEqualTo(1);
    assertThat(dropped("test.a", "export_failed")).isZero();
    assertThat(exportErrors()).isZero();
    // The partial success was not retried
    assertThat(requests).hasSize(2);
  }

  @Test
  void shouldCountRejectedRequestAsFailedCall() throws InterruptedException {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    awaitRequests(1);
    responder = () -> new Reply(400, "");
    events.emit(TelemetryEvent.of("test.a", 2L, Map.of()));
    events.emit(TelemetryEvent.of("test.a", 2L, Map.of()));
    events.flush().join(5, TimeUnit.SECONDS);

    assertThat(exportErrors()).isEqualTo(1);
    assertThat(dropped("test.a", "export_failed")).isEqualTo(2);
  }

  @Test
  void shouldCountUndecodableAcknowledgementAsFailedCall() throws InterruptedException {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    awaitRequests(1);
    responder = () -> new Reply(200, "0a05");
    events.emit(TelemetryEvent.of("test.a", 2L, Map.of()));
    events.flush().join(5, TimeUnit.SECONDS);

    assertThat(exportErrors()).isEqualTo(1);
    assertThat(dropped("test.a", "export_failed")).isEqualTo(1);
  }

  private void awaitRequests(final int count) throws InterruptedException {
    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (requests.size() < count && System.nanoTime() < deadline) {
      Thread.sleep(10);
    }
    assertThat(requests).hasSizeGreaterThanOrEqualTo(count);
  }

  private long dropped(final String event, final String reason) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.TELEMETRY_EVENTS, "dropped_total", event, reason);
  }

  private long exportErrors() {
    return metricsSystem.getCounterValue(
        TekuMetricCategory.TELEMETRY_EVENTS, "export_errors_total");
  }
}
