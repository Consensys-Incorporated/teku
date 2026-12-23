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

import io.opentelemetry.common.ComponentLoader;
import io.opentelemetry.exporter.otlp.http.logs.OtlpHttpLogRecordExporter;
import io.opentelemetry.exporter.otlp.http.logs.OtlpHttpLogRecordExporterBuilder;
import io.opentelemetry.exporter.otlp.logs.OtlpGrpcLogRecordExporter;
import io.opentelemetry.exporter.otlp.logs.OtlpGrpcLogRecordExporterBuilder;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/**
 * OTLP Logs export settings, read from the standard {@code OTEL_*} environment variables as the
 * {@code eth.telemetry/0.4} contract requires.
 *
 * <p>Signal-specific {@code OTEL_EXPORTER_OTLP_LOGS_*} variables take precedence over the general
 * {@code OTEL_EXPORTER_OTLP_*} ones, and an empty variable counts as unset. The protocol defaults
 * to {@code grpc}. A general endpoint is a base URL, to which {@code /v1/logs} is appended for
 * {@code http/protobuf}; a signal-specific endpoint is used as supplied.
 *
 * @param endpoint the OTLP Logs endpoint
 * @param headers export request headers; never logged
 * @param timeout the export timeout
 * @param nodeId the {@code eth.node.id} resource attribute
 * @param serviceName the {@code service.name} resource attribute
 * @param resourceAttributes every resource attribute to export except {@code service.instance.id}
 * @param ignoredInstanceId whether a {@code service.instance.id} was supplied, and ignored
 */
public record OtlpLogsSettings(
    Protocol protocol,
    String endpoint,
    Map<String, String> headers,
    boolean gzip,
    Duration timeout,
    Optional<byte[]> certificate,
    Optional<byte[]> clientCertificate,
    Optional<byte[]> clientKey,
    String nodeId,
    String serviceName,
    Map<String, String> resourceAttributes,
    boolean ignoredInstanceId) {

  public static final String NODE_ID_ATTRIBUTE = "eth.node.id";
  public static final String SERVICE_NAME_ATTRIBUTE = "service.name";
  public static final String SERVICE_INSTANCE_ID_ATTRIBUTE = "service.instance.id";

  static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
  private static final int MAX_IDENTITY_BYTES = 256;

  public enum Protocol {
    GRPC("grpc", "http://localhost:4317"),
    HTTP_PROTOBUF("http/protobuf", "http://localhost:4318/v1/logs");

    private final String name;
    private final String defaultEndpoint;

    Protocol(final String name, final String defaultEndpoint) {
      this.name = name;
      this.defaultEndpoint = defaultEndpoint;
    }

    @Override
    public String toString() {
      return name;
    }
  }

  public static OtlpLogsSettings fromEnvironment(final String defaultServiceName) {
    return parse(System::getenv, defaultServiceName);
  }

  /**
   * Parses the settings from the given environment variables.
   *
   * @throws IllegalArgumentException for a malformed or unsupported setting, or no {@code
   *     eth.node.id}; the message never contains header values
   */
  static OtlpLogsSettings parse(
      final Function<String, String> environment, final String defaultServiceName) {
    final Function<String, Optional<String>> get =
        name -> Optional.ofNullable(environment.apply(name)).filter(value -> !value.isEmpty());
    final Function<String, Optional<String>> setting =
        suffix ->
            get.apply("OTEL_EXPORTER_OTLP_LOGS_" + suffix)
                .or(() -> get.apply("OTEL_EXPORTER_OTLP_" + suffix));

    final Protocol protocol =
        switch (setting.apply("PROTOCOL").orElse("grpc")) {
          case "grpc" -> Protocol.GRPC;
          case "http/protobuf" -> Protocol.HTTP_PROTOBUF;
          default ->
              throw new IllegalArgumentException(
                  "OTLP Logs protocol must be grpc or http/protobuf");
        };

    final String endpoint;
    final Optional<String> logsEndpoint = get.apply("OTEL_EXPORTER_OTLP_LOGS_ENDPOINT");
    final Optional<String> baseEndpoint = get.apply("OTEL_EXPORTER_OTLP_ENDPOINT");
    if (logsEndpoint.isPresent()) {
      endpoint = logsEndpoint.get();
    } else if (baseEndpoint.isPresent() && protocol == Protocol.HTTP_PROTOBUF) {
      final URI base = validateEndpoint(baseEndpoint.get(), protocol);
      endpoint =
          base.getScheme()
              + "://"
              + base.getRawAuthority()
              + stripTrailingSlashes(base.getRawPath())
              + "/v1/logs"
              + (base.getRawQuery() == null ? "" : "?" + base.getRawQuery());
    } else {
      endpoint = baseEndpoint.orElse(protocol.defaultEndpoint);
    }
    final boolean https = validateEndpoint(endpoint, protocol).getScheme().equals("https");

    final Map<String, String> resourceAttributes =
        parseKeyValues(
            get.apply("OTEL_RESOURCE_ATTRIBUTES").orElse(""), "OTEL_RESOURCE_ATTRIBUTES");
    final String nodeId = resourceAttributes.get(NODE_ID_ATTRIBUTE);
    if (nodeId == null) {
      throw new IllegalArgumentException(
          "OTEL_RESOURCE_ATTRIBUTES must provide eth.node.id when telemetry events are enabled");
    }
    checkIdentity(nodeId, NODE_ID_ATTRIBUTE);
    final String serviceName =
        get.apply("OTEL_SERVICE_NAME")
            .or(() -> Optional.ofNullable(resourceAttributes.get(SERVICE_NAME_ATTRIBUTE)))
            .orElse(defaultServiceName);
    checkIdentity(serviceName, SERVICE_NAME_ATTRIBUTE);
    final boolean ignoredInstanceId =
        resourceAttributes.remove(SERVICE_INSTANCE_ID_ATTRIBUTE) != null;
    resourceAttributes.put(SERVICE_NAME_ATTRIBUTE, serviceName);

    final Map<String, String> headers =
        parseKeyValues(setting.apply("HEADERS").orElse(""), "OTLP headers");
    headers.forEach((name, value) -> checkHeader(name, value, protocol));

    final boolean gzip =
        switch (setting.apply("COMPRESSION").orElse("")) {
          case "" -> false;
          case "gzip" -> true;
          default ->
              throw new IllegalArgumentException(
                  "OTLP Logs compression must be unset (uncompressed) or gzip");
        };

    final Duration timeout =
        setting.apply("TIMEOUT").map(OtlpLogsSettings::parseTimeout).orElse(null);

    final Optional<byte[]> certificate = setting.apply("CERTIFICATE").map(f -> read(f, "CA"));
    final Optional<byte[]> clientCertificate =
        setting.apply("CLIENT_CERTIFICATE").map(f -> read(f, "client certificate"));
    final Optional<byte[]> clientKey = setting.apply("CLIENT_KEY").map(f -> read(f, "client key"));
    if (clientCertificate.isPresent() != clientKey.isPresent()) {
      throw new IllegalArgumentException(
          "OTLP client certificate and client key must be supplied together");
    }
    if ((certificate.isPresent() || clientKey.isPresent()) && !https) {
      throw new IllegalArgumentException("OTLP certificate settings require an https endpoint");
    }

    return new OtlpLogsSettings(
        protocol,
        endpoint,
        Collections.unmodifiableMap(headers),
        gzip,
        timeout == null ? DEFAULT_TIMEOUT : timeout,
        certificate,
        clientCertificate,
        clientKey,
        nodeId,
        serviceName,
        Collections.unmodifiableMap(resourceAttributes),
        ignoredInstanceId);
  }

  /**
   * Creates the SDK exporter for these settings. Its sender is loaded through {@code
   * componentLoader}, which lets the caller observe OTLP acknowledgements.
   */
  LogRecordExporter createExporter(final ComponentLoader componentLoader) {
    return switch (protocol) {
      case GRPC -> {
        final OtlpGrpcLogRecordExporterBuilder builder =
            OtlpGrpcLogRecordExporter.builder()
                .setComponentLoader(componentLoader)
                .setEndpoint(endpoint)
                .setTimeout(timeout)
                .setCompression(gzip ? "gzip" : "none");
        headers.forEach(builder::addHeader);
        certificate.ifPresent(builder::setTrustedCertificates);
        clientKey.ifPresent(key -> builder.setClientTls(key, clientCertificate.orElseThrow()));
        yield builder.build();
      }
      case HTTP_PROTOBUF -> {
        final OtlpHttpLogRecordExporterBuilder builder =
            OtlpHttpLogRecordExporter.builder()
                .setComponentLoader(componentLoader)
                .setEndpoint(endpoint)
                .setTimeout(timeout)
                .setCompression(gzip ? "gzip" : "none");
        headers.forEach(builder::addHeader);
        certificate.ifPresent(builder::setTrustedCertificates);
        clientKey.ifPresent(key -> builder.setClientTls(key, clientCertificate.orElseThrow()));
        yield builder.build();
      }
    };
  }

  /**
   * Describes the settings without headers, certificates or the endpoint's query, which may hold
   * secrets.
   */
  @Override
  public String toString() {
    return "OtlpLogsSettings{protocol="
        + protocol
        + ", endpoint="
        + loggableEndpoint()
        + ", gzip="
        + gzip
        + ", timeout="
        + timeout
        + ", headers="
        + headers.size()
        + ", tls="
        + (certificate.isPresent() || clientKey.isPresent())
        + "}";
  }

  private static URI validateEndpoint(final String endpoint, final Protocol protocol) {
    final URI uri;
    try {
      uri = new URI(endpoint);
    } catch (final URISyntaxException e) {
      throw new IllegalArgumentException("Invalid OTLP Logs endpoint URL");
    }
    // The authority is checked directly: URI only parses a host without underscores, which
    // container and service names often have
    if (!endpoint.strip().equals(endpoint)
        || uri.getScheme() == null
        || !(uri.getScheme().equals("http") || uri.getScheme().equals("https"))
        || !isValidAuthority(uri.getRawAuthority())
        || uri.getRawFragment() != null) {
      throw new IllegalArgumentException(
          "OTLP Logs endpoint requires an http or https URL with a host, no credentials or"
              + " fragment, and a nonzero port");
    }
    if (protocol == Protocol.GRPC
        && (!(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/"))
            || uri.getRawQuery() != null)) {
      throw new IllegalArgumentException("OTLP gRPC endpoints do not accept a path or query");
    }
    return uri;
  }

  /** Whether an authority is a host with an optional port from 1 to 65535, and no user info. */
  private static boolean isValidAuthority(final String authority) {
    if (authority == null || authority.isEmpty() || authority.contains("@")) {
      return false;
    }
    final int colon = authority.lastIndexOf(':');
    if (colon <= authority.lastIndexOf(']')) {
      return true;
    }
    final String port = authority.substring(colon + 1);
    if (colon == 0
        || port.isEmpty()
        || port.length() > 5
        || !port.chars().allMatch(c -> c >= '0' && c <= '9')) {
      return false;
    }
    try {
      final int number = Integer.parseInt(port);
      return number > 0 && number <= 65_535;
    } catch (final NumberFormatException e) {
      return false;
    }
  }

  /** The endpoint without its query, which may carry credentials, for logging. */
  private String loggableEndpoint() {
    final int query = endpoint.indexOf('?');
    return query < 0 ? endpoint : endpoint.substring(0, query) + "?<redacted>";
  }

  private static String stripTrailingSlashes(final String path) {
    int end = path.length();
    while (end > 0 && path.charAt(end - 1) == '/') {
      end--;
    }
    return path.substring(0, end);
  }

  private static Duration parseTimeout(final String value) {
    final long millis;
    try {
      millis = Long.parseLong(value);
    } catch (final NumberFormatException e) {
      throw new IllegalArgumentException("OTLP timeout must be a positive integer of milliseconds");
    }
    if (millis <= 0) {
      throw new IllegalArgumentException("OTLP timeout must be a positive integer of milliseconds");
    }
    return Duration.ofMillis(millis);
  }

  private static byte[] read(final String file, final String description) {
    try {
      return Files.readAllBytes(Path.of(file));
    } catch (final IOException | RuntimeException e) {
      throw new IllegalArgumentException("Cannot read the OTLP " + description + " file");
    }
  }

  private static void checkIdentity(final String value, final String attribute) {
    final int length = value.getBytes(StandardCharsets.UTF_8).length;
    if (value.isBlank() || length > MAX_IDENTITY_BYTES) {
      throw new IllegalArgumentException(
          attribute + " must be a nonblank value of at most " + MAX_IDENTITY_BYTES + " bytes");
    }
  }

  private static void checkHeader(final String name, final String value, final Protocol protocol) {
    if (!name.chars().allMatch(OtlpLogsSettings::isTokenChar)) {
      throw new IllegalArgumentException("Invalid OTLP header name");
    }
    if (!value.chars().allMatch(c -> c == '\t' || (c >= 0x20 && c < 0x7f))) {
      throw new IllegalArgumentException("Invalid OTLP header value for " + name);
    }
    if (protocol == Protocol.GRPC
        && (name.endsWith("-bin") || name.chars().anyMatch(c -> c >= 'A' && c <= 'Z'))) {
      throw new IllegalArgumentException(
          "OTLP gRPC headers require lowercase names; binary headers are unsupported");
    }
  }

  private static boolean isTokenChar(final int c) {
    return (c >= 'a' && c <= 'z')
        || (c >= 'A' && c <= 'Z')
        || (c >= '0' && c <= '9')
        || "!#$%&'*+-.^_`|~".indexOf(c) >= 0;
  }

  /**
   * Parses the W3C-baggage-style {@code key=value,key=value} list used by {@code
   * OTEL_RESOURCE_ATTRIBUTES} and {@code OTEL_EXPORTER_OTLP_HEADERS}, percent-decoding keys and
   * values. Duplicate and empty keys are rejected.
   */
  static Map<String, String> parseKeyValues(final String value, final String name) {
    final Map<String, String> result = new LinkedHashMap<>();
    if (value.isEmpty()) {
      return result;
    }
    for (final String pair : value.split(",", -1)) {
      final int separator = pair.indexOf('=');
      if (separator < 0) {
        throw new IllegalArgumentException("Malformed " + name + " key=value list");
      }
      final String key = percentDecode(pair.substring(0, separator).strip(), name);
      final String entry = percentDecode(pair.substring(separator + 1).strip(), name);
      if (key.isEmpty()) {
        throw new IllegalArgumentException("Empty key in " + name);
      }
      if (result.put(key, entry) != null) {
        throw new IllegalArgumentException("Duplicate key in " + name);
      }
    }
    return result;
  }

  private static String percentDecode(final String value, final String name) {
    if (value.indexOf('%') < 0) {
      return value;
    }
    final ByteArrayOutputStream bytes = new ByteArrayOutputStream(value.length());
    for (int i = 0; i < value.length(); i++) {
      final int c = value.codePointAt(i);
      if (c != '%') {
        bytes.writeBytes(Character.toString(c).getBytes(StandardCharsets.UTF_8));
        i += Character.charCount(c) - 1;
        continue;
      }
      if (i + 2 >= value.length()) {
        throw new IllegalArgumentException("Invalid percent encoding in " + name);
      }
      final int high = Character.digit(value.charAt(i + 1), 16);
      final int low = Character.digit(value.charAt(i + 2), 16);
      if (high < 0 || low < 0) {
        throw new IllegalArgumentException("Invalid percent encoding in " + name);
      }
      bytes.write(high * 16 + low);
      i += 2;
    }
    try {
      return StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes.toByteArray()))
          .toString();
    } catch (final CharacterCodingException e) {
      throw new IllegalArgumentException(name + " must be UTF-8");
    }
  }
}
