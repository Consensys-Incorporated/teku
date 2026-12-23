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

import java.io.IOException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import okhttp3.Headers;
import okhttp3.Protocol;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;

/**
 * Exercises the SDK's OTLP/gRPC exporter and its real gRPC sender, with the acknowledgement-reading
 * wrapper, against a loopback HTTP/2 server answering as an OTLP collector.
 */
class OtlpGrpcLoopbackTest {

  private static final TelemetryEventFamily FAMILY =
      new TelemetryEventFamily("test", "test.context", Set.of("test.context", "test.a"));
  // partial_success { rejected_log_records: 1, error_message: "x" }
  private static final String REJECTED_ONE = "0a050801120178";

  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final MockWebServer server = new MockWebServer();
  private OtlpTelemetryEvents events;

  @BeforeEach
  void setUp() throws IOException {
    server.setProtocols(List.of(Protocol.H2_PRIOR_KNOWLEDGE));
    server.start();
    final OtlpLogsSettings settings =
        OtlpLogsSettings.parse(
            Map.of(
                    "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT",
                    "http://127.0.0.1:" + server.getPort(),
                    "OTEL_RESOURCE_ATTRIBUTES",
                    "eth.node.id=node-a")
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
  void tearDown() throws IOException {
    events.close();
    server.shutdown();
  }

  @Test
  void shouldCountPartialSuccessFromGrpcResponse() throws InterruptedException {
    server.enqueue(grpcResponse(""));
    server.enqueue(grpcResponse(REJECTED_ONE));
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    IntStream.range(0, 3).forEach(i -> events.emit(TelemetryEvent.of("test.a", 2L, Map.of())));
    events.flush().join(5, TimeUnit.SECONDS);

    final RecordedRequest context = server.takeRequest(5, TimeUnit.SECONDS);
    assertThat(context.getPath())
        .isEqualTo("/opentelemetry.proto.collector.logs.v1.LogsService/Export");
    assertThat(context.getHeader("content-type")).isEqualTo("application/grpc");
    assertThat(server.takeRequest(5, TimeUnit.SECONDS)).isNotNull();
    assertThat(dropped("test.a", "export_rejected")).isEqualTo(1);
    assertThat(dropped("test.a", "export_failed")).isZero();
    assertThat(exportErrors()).isZero();
    // The partial success was not retried
    assertThat(server.getRequestCount()).isEqualTo(2);
  }

  @Test
  void shouldCountFullAcknowledgementWithoutDrops() {
    server.enqueue(grpcResponse(""));
    server.enqueue(grpcResponse("0a00"));
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.a", 2L, Map.of()));
    events.flush().join(5, TimeUnit.SECONDS);

    assertThat(server.getRequestCount()).isEqualTo(2);
    assertThat(dropped("test.a", "export_rejected")).isZero();
    assertThat(dropped("test.a", "export_failed")).isZero();
    assertThat(exportErrors()).isZero();
  }

  /** A unary gRPC response: a length-prefixed message, then an OK status in the trailers. */
  private static MockResponse grpcResponse(final String messageHex) {
    final byte[] message = HexFormat.of().parseHex(messageHex);
    final Buffer body = new Buffer().writeByte(0).writeInt(message.length).write(message);
    return new MockResponse()
        .setHeader("content-type", "application/grpc")
        .setBody(body)
        .setTrailers(Headers.of("grpc-status", "0"));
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
