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

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tech.pegasys.teku.infrastructure.telemetry.OtlpLogsSettings.Protocol;

class OtlpLogsSettingsTest {

  private static OtlpLogsSettings parse(final String... entries) {
    final Map<String, String> environment = new HashMap<>();
    environment.put("OTEL_RESOURCE_ATTRIBUTES", "eth.node.id=node-a");
    for (int i = 0; i < entries.length; i += 2) {
      environment.put(entries[i], entries[i + 1]);
    }
    return OtlpLogsSettings.parse(environment::get, "teku-bn");
  }

  @Test
  void shouldDefaultToGrpcOnLocalhost() {
    final OtlpLogsSettings settings = parse();
    assertThat(settings.protocol()).isEqualTo(Protocol.GRPC);
    assertThat(settings.endpoint()).isEqualTo("http://localhost:4317");
    assertThat(settings.gzip()).isFalse();
    assertThat(settings.timeout()).isEqualTo(Duration.ofSeconds(10));
    assertThat(settings.headers()).isEmpty();
    assertThat(settings.nodeId()).isEqualTo("node-a");
    assertThat(settings.serviceName()).isEqualTo("teku-bn");
    assertThat(settings.resourceAttributes())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of("eth.node.id", "node-a", "service.name", "teku-bn"));
    assertThat(settings.ignoredInstanceId()).isFalse();
    assertThat(parse("OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf").endpoint())
        .isEqualTo("http://localhost:4318/v1/logs");
  }

  @Test
  void shouldPreferSignalSpecificSettings() {
    final OtlpLogsSettings settings =
        parse(
            "OTEL_EXPORTER_OTLP_PROTOCOL", "grpc",
            "OTEL_EXPORTER_OTLP_LOGS_PROTOCOL", "http/protobuf",
            "OTEL_EXPORTER_OTLP_ENDPOINT", "https://collector/base/",
            "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT", "https://collector/custom/logs",
            "OTEL_EXPORTER_OTLP_TIMEOUT", "1",
            "OTEL_EXPORTER_OTLP_LOGS_TIMEOUT", "1250",
            "OTEL_EXPORTER_OTLP_HEADERS", "authorization=discarded",
            "OTEL_EXPORTER_OTLP_LOGS_HEADERS", "authorization=kept");
    assertThat(settings.protocol()).isEqualTo(Protocol.HTTP_PROTOBUF);
    assertThat(settings.endpoint()).isEqualTo("https://collector/custom/logs");
    assertThat(settings.timeout()).isEqualTo(Duration.ofMillis(1250));
    assertThat(settings.headers())
        .containsExactlyInAnyOrderEntriesOf(Map.of("authorization", "kept"));
  }

  @ParameterizedTest
  @CsvSource({
    "https://collector/base/, https://collector/base/v1/logs",
    "https://collector/base, https://collector/base/v1/logs",
    "http://collector:4318, http://collector:4318/v1/logs",
    "http://collector:4318/, http://collector:4318/v1/logs",
  })
  void shouldAppendSignalPathToGeneralHttpEndpoint(final String base, final String expected) {
    assertThat(
            parse(
                    "OTEL_EXPORTER_OTLP_PROTOCOL",
                    "http/protobuf",
                    "OTEL_EXPORTER_OTLP_ENDPOINT",
                    base)
                .endpoint())
        .isEqualTo(expected);
  }

  @Test
  void shouldUseGeneralGrpcEndpointAsSupplied() {
    assertThat(parse("OTEL_EXPORTER_OTLP_ENDPOINT", "http://xatu-sentry:4317").endpoint())
        .isEqualTo("http://xatu-sentry:4317");
  }

  @Test
  void shouldTreatEmptyVariablesAsUnset() {
    final OtlpLogsSettings settings =
        parse(
            "OTEL_EXPORTER_OTLP_LOGS_PROTOCOL", "",
            "OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf",
            "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT", "",
            "OTEL_EXPORTER_OTLP_ENDPOINT", "https://collector/base",
            "OTEL_EXPORTER_OTLP_LOGS_HEADERS", "",
            "OTEL_EXPORTER_OTLP_HEADERS", "authorization=Bearer%20test",
            "OTEL_EXPORTER_OTLP_LOGS_TIMEOUT", "",
            "OTEL_EXPORTER_OTLP_TIMEOUT", "42",
            "OTEL_SERVICE_NAME", "",
            "OTEL_EXPORTER_OTLP_LOGS_CERTIFICATE", "",
            "OTEL_EXPORTER_OTLP_LOGS_COMPRESSION", "",
            "OTEL_EXPORTER_OTLP_COMPRESSION", "gzip");
    assertThat(settings.endpoint()).isEqualTo("https://collector/base/v1/logs");
    assertThat(settings.protocol()).isEqualTo(Protocol.HTTP_PROTOBUF);
    assertThat(settings.timeout()).isEqualTo(Duration.ofMillis(42));
    assertThat(settings.serviceName()).isEqualTo("teku-bn");
    assertThat(settings.headers())
        .containsExactlyInAnyOrderEntriesOf(Map.of("authorization", "Bearer test"));
    assertThat(settings.certificate()).isEmpty();
    assertThat(settings.gzip()).isTrue();
  }

  @Test
  void shouldDecodeHeadersAndResourceAttributes() {
    final OtlpLogsSettings settings =
        parse(
            "OTEL_EXPORTER_OTLP_LOGS_HEADERS",
                "authorization=Bearer%20example%2Cvalue,x-test=a+b%3Dc",
            "OTEL_EXPORTER_OTLP_LOGS_COMPRESSION", "gzip",
            "OTEL_RESOURCE_ATTRIBUTES",
                "eth.node.id=node%2Da, service.instance.id=ignored,"
                    + "deployment.environment.name=devnet",
            "OTEL_SERVICE_NAME", "custom-bn");
    assertThat(settings.headers())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of("authorization", "Bearer example,value", "x-test", "a+b=c"));
    assertThat(settings.gzip()).isTrue();
    assertThat(settings.nodeId()).isEqualTo("node-a");
    assertThat(settings.serviceName()).isEqualTo("custom-bn");
    assertThat(settings.ignoredInstanceId()).isTrue();
    assertThat(settings.resourceAttributes())
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(
                "eth.node.id", "node-a",
                "service.name", "custom-bn",
                "deployment.environment.name", "devnet"));
    assertThat(settings.toString()).doesNotContain("Bearer").doesNotContain("example");
  }

  @Test
  void shouldTakeServiceNameFromResourceAttributesWhenNotSetDirectly() {
    assertThat(
            parse("OTEL_RESOURCE_ATTRIBUTES", "eth.node.id=node-a,service.name=teku-custom")
                .serviceName())
        .isEqualTo("teku-custom");
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "OTEL_RESOURCE_ATTRIBUTES|''",
        "OTEL_RESOURCE_ATTRIBUTES|deployment.environment.name=devnet",
        "OTEL_RESOURCE_ATTRIBUTES|eth.node.id=",
        "OTEL_RESOURCE_ATTRIBUTES|eth.node.id=%20",
        "OTEL_RESOURCE_ATTRIBUTES|eth.node.id=a,eth.node.id=b",
        "OTEL_RESOURCE_ATTRIBUTES|eth.node.id=a,=b",
        "OTEL_RESOURCE_ATTRIBUTES|eth.node.id=%ff",
        "OTEL_SERVICE_NAME|' '",
        "OTEL_EXPORTER_OTLP_PROTOCOL|http/json",
        "OTEL_EXPORTER_OTLP_LOGS_PROTOCOL|GRPC",
        "OTEL_EXPORTER_OTLP_LOGS_TIMEOUT|0",
        "OTEL_EXPORTER_OTLP_LOGS_TIMEOUT|-5",
        "OTEL_EXPORTER_OTLP_LOGS_TIMEOUT|NaN",
        "OTEL_EXPORTER_OTLP_LOGS_TIMEOUT|1.5",
        "OTEL_EXPORTER_OTLP_LOGS_COMPRESSION|zstd",
        "OTEL_EXPORTER_OTLP_LOGS_COMPRESSION|none",
        "OTEL_EXPORTER_OTLP_LOGS_HEADERS|broken",
        "OTEL_EXPORTER_OTLP_LOGS_HEADERS|authorization=%zz",
        "OTEL_EXPORTER_OTLP_LOGS_HEADERS|authorization=%4",
        "OTEL_EXPORTER_OTLP_LOGS_HEADERS|authorization=a%0Db",
        "OTEL_EXPORTER_OTLP_LOGS_HEADERS|x=a,x=b",
        "OTEL_EXPORTER_OTLP_LOGS_HEADERS|x-bin=raw",
        "OTEL_EXPORTER_OTLP_LOGS_HEADERS|X-Upper=raw",
        "OTEL_EXPORTER_OTLP_LOGS_HEADERS|bad name=raw",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|collector:4317",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|ftp://collector:4317",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://user:pass@collector:4317",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://collector:4317#fragment",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://collector:0",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://collector:65536",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://collector:\uFF14\uFF13\uFF11\uFF17",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://collector:",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://otel_user@otel_collector:4317",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://:4317",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http:///v1/logs",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://collector:4317/v1/logs",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|http://collector:4317?x=y",
        "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT|' http://collector:4317'",
        "OTEL_EXPORTER_OTLP_ENDPOINT|http://collector:4317/base",
        "OTEL_EXPORTER_OTLP_LOGS_CERTIFICATE|/definitely/missing",
      })
  void shouldRejectInvalidSetting(final String name, final String value) {
    assertThatThrownBy(() -> parse(name, value)).isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void shouldAcceptHostnamesWithUnderscores() {
    final OtlpLogsSettings settings =
        parse("OTEL_EXPORTER_OTLP_LOGS_ENDPOINT", "http://otel_collector:4317");
    assertThat(settings.endpoint()).isEqualTo("http://otel_collector:4317");
    assertThat(
            parse(
                    "OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf",
                    "OTEL_EXPORTER_OTLP_ENDPOINT", "http://otel_collector:4318")
                .endpoint())
        .isEqualTo("http://otel_collector:4318/v1/logs");
    final LogRecordExporter exporter =
        settings.createExporter(OtlpAcknowledgements.componentLoader(getClass().getClassLoader()));
    exporter.shutdown();
  }

  @Test
  void shouldAcceptIpv6Endpoints() {
    assertThat(parse("OTEL_EXPORTER_OTLP_LOGS_ENDPOINT", "http://[::1]:4317").endpoint())
        .isEqualTo("http://[::1]:4317");
  }

  @Test
  void shouldNotDescribeEndpointQuery() {
    final OtlpLogsSettings settings =
        parse(
            "OTEL_EXPORTER_OTLP_LOGS_PROTOCOL", "http/protobuf",
            "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT", "http://collector:4318/v1/logs?token=abc");
    assertThat(settings.toString())
        .contains("http://collector:4318/v1/logs?<redacted>")
        .doesNotContain("abc");
  }

  @Test
  void shouldDecodeSupplementaryCharactersAlongsidePercentEncoding() {
    assertThat(parse("OTEL_RESOURCE_ATTRIBUTES", "eth.node.id=node%20\uD83D\uDE00").nodeId())
        .isEqualTo("node \uD83D\uDE00");
  }

  @Test
  void shouldAllowHttpPathsAndUppercaseHeaders() {
    final OtlpLogsSettings settings =
        parse(
            "OTEL_EXPORTER_OTLP_LOGS_PROTOCOL", "http/protobuf",
            "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT", "http://collector:4318/custom/logs?tenant=a",
            "OTEL_EXPORTER_OTLP_LOGS_HEADERS", "X-Scope-OrgID=a");
    assertThat(settings.endpoint()).isEqualTo("http://collector:4318/custom/logs?tenant=a");
    assertThat(settings.headers()).containsEntry("X-Scope-OrgID", "a");
  }

  @Test
  void shouldNotIncludeHeaderValueInError() {
    assertThatThrownBy(() -> parse("OTEL_EXPORTER_OTLP_LOGS_HEADERS", "authorization=sec%0Dret"))
        .hasMessageNotContaining("sec");
  }

  @Test
  void shouldReadCertificatesForHttpsEndpoints(@TempDir final Path dir) throws IOException {
    final Path ca = Files.writeString(dir.resolve("ca.pem"), "ca");
    final Path cert = Files.writeString(dir.resolve("cert.pem"), "cert");
    final Path key = Files.writeString(dir.resolve("key.pem"), "key");
    final OtlpLogsSettings settings =
        parse(
            "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT", "https://collector:4317",
            "OTEL_EXPORTER_OTLP_CERTIFICATE", ca.toString(),
            "OTEL_EXPORTER_OTLP_LOGS_CLIENT_CERTIFICATE", cert.toString(),
            "OTEL_EXPORTER_OTLP_LOGS_CLIENT_KEY", key.toString());
    assertThat(settings.certificate()).contains("ca".getBytes(UTF_8));
    assertThat(settings.clientCertificate()).contains("cert".getBytes(UTF_8));
    assertThat(settings.clientKey()).contains("key".getBytes(UTF_8));

    assertThatThrownBy(
            () ->
                parse(
                    "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT",
                    "https://collector:4317",
                    "OTEL_EXPORTER_OTLP_LOGS_CLIENT_CERTIFICATE",
                    cert.toString()))
        .hasMessageContaining("together");
    assertThatThrownBy(
            () ->
                parse(
                    "OTEL_EXPORTER_OTLP_LOGS_ENDPOINT",
                    "http://collector:4317",
                    "OTEL_EXPORTER_OTLP_LOGS_CERTIFICATE",
                    ca.toString()))
        .hasMessageContaining("https");
  }

  @Test
  void shouldCreateExporterForEachProtocol() {
    for (final String protocol : new String[] {"grpc", "http/protobuf"}) {
      final LogRecordExporter exporter =
          parse(
                  "OTEL_EXPORTER_OTLP_PROTOCOL", protocol,
                  "OTEL_EXPORTER_OTLP_COMPRESSION", "gzip",
                  "OTEL_EXPORTER_OTLP_HEADERS", "authorization=x")
              .createExporter(OtlpAcknowledgements.componentLoader(getClass().getClassLoader()));
      assertThat(exporter).isNotNull();
      exporter.shutdown();
    }
  }
}
