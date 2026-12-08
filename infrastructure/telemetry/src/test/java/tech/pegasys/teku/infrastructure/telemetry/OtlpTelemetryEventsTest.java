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
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static tech.pegasys.teku.infrastructure.telemetry.TelemetryRecordAttributes.CONTEXT_ID_KEY;
import static tech.pegasys.teku.infrastructure.telemetry.TelemetryRecordAttributes.ERROR_TYPE_KEY;
import static tech.pegasys.teku.infrastructure.telemetry.TelemetryRecordAttributes.EVENT_SEQ_KEY;
import static tech.pegasys.teku.infrastructure.telemetry.TelemetryRecordAttributes.MODE_KEY;
import static tech.pegasys.teku.infrastructure.telemetry.TelemetryRecordAttributes.SCHEMA_VERSION_KEY;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.Value;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.assertj.core.data.Offset;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.metrics.TekuMetricCategory;
import tech.pegasys.teku.infrastructure.telemetry.OtlpAcknowledgements.Acknowledgement;
import tech.pegasys.teku.infrastructure.version.VersionProvider;

class OtlpTelemetryEventsTest {

  private static final TelemetryEventFamily FAMILY =
      new TelemetryEventFamily("test", "test.context", Set.of("test.context", "test.a", "test.b"));
  private static final String PROCESS_ID = "11111111-1111-4111-8111-111111111111";
  private static final Map<String, String> RESOURCE =
      Map.of(
          "eth.node.id", "node-a",
          "service.name", "teku-bn",
          "deployment.environment.name", "devnet");

  // Records are exported only by a flush or a full batch, not by the processor's timer
  private static final Duration NO_SCHEDULED_EXPORT = Duration.ofHours(1);
  private static final Duration FLUSH_TIMEOUT = Duration.ofSeconds(10);

  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final RecordingExporter exporter = new RecordingExporter();
  private OtlpTelemetryEvents events = create(16);

  private OtlpTelemetryEvents create(final int maxQueued) {
    return new OtlpTelemetryEvents(
        List.of(FAMILY),
        exporter,
        RESOURCE,
        PROCESS_ID,
        metricsSystem,
        maxQueued,
        Duration.ofMillis(100),
        Duration.ofMillis(200),
        NO_SCHEDULED_EXPORT);
  }

  @AfterEach
  void tearDown() {
    events.close();
  }

  @Test
  void shouldExportContextAloneWithEnvelopeAndResource() {
    events.publishContext(TelemetryEvent.of("test.context", 1_000L, Map.of("network", "devnet")));

    assertThat(exporter.requests).hasSize(1);
    final LogRecordData context = exporter.requests.getFirst().getFirst();
    assertThat(context.getEventName()).isEqualTo("test.context");
    assertThat(context.getTimestampEpochNanos()).isEqualTo(1_000L);
    assertThat(context.getAttributes().get(CONTEXT_ID_KEY)).isEqualTo("test-0");
    assertThat(context.getAttributes().get(EVENT_SEQ_KEY)).isZero();
    assertThat(context.getAttributes().get(AttributeKey.stringKey("test.network")))
        .isEqualTo("devnet");

    final Attributes resource = context.getResource().getAttributes();
    assertThat(resource.asMap())
        .containsOnlyKeys(
            AttributeKey.stringKey("eth.node.id"),
            AttributeKey.stringKey("service.name"),
            AttributeKey.stringKey("service.instance.id"),
            AttributeKey.stringKey("deployment.environment.name"));
    assertThat(resource.get(AttributeKey.stringKey("service.instance.id"))).isEqualTo(PROCESS_ID);
    assertThat(resource.get(AttributeKey.stringKey("eth.node.id"))).isEqualTo("node-a");
    assertThat(resource.get(AttributeKey.stringKey("service.name"))).isEqualTo("teku-bn");
    assertThat(context.getInstrumentationScopeInfo().getName()).isEqualTo("teku.eth.telemetry");
    assertThat(context.getInstrumentationScopeInfo().getVersion())
        .isEqualTo(VersionProvider.IMPLEMENTATION_VERSION);
  }

  @Test
  void shouldKeepServiceVersionSuppliedByOperator() {
    events.close();
    events =
        new OtlpTelemetryEvents(
            List.of(FAMILY),
            exporter,
            Map.of("eth.node.id", "node-a", "service.name", "teku-bn", "service.version", "custom"),
            PROCESS_ID,
            metricsSystem,
            16,
            Duration.ofMillis(100),
            Duration.ofMillis(200),
            NO_SCHEDULED_EXPORT);
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));

    assertThat(
            exporter
                .requests
                .getFirst()
                .getFirst()
                .getResource()
                .getAttributes()
                .get(AttributeKey.stringKey("service.version")))
        .isEqualTo("custom");
  }

  @Test
  void shouldExportFamilyWhoseNamespaceIsNotItsSelector() {
    final TelemetryEventFamily namespaced =
        new TelemetryEventFamily(
            "cl", "eth.cl", "eth.cl.context", Set.of("eth.cl.context", "eth.cl.object_stage"));
    events.close();
    exporter.requests.clear();
    events =
        new OtlpTelemetryEvents(
            List.of(FAMILY, namespaced),
            exporter,
            Map.of("eth.node.id", "node-a", "service.name", "teku-bn"),
            PROCESS_ID,
            metricsSystem,
            16,
            Duration.ofMillis(100),
            Duration.ofMillis(200),
            NO_SCHEDULED_EXPORT);

    assertThat(events.isEnabled("cl")).isTrue();
    events.publishContext(TelemetryEvent.of("eth.cl.context", 1_000L, Map.of("protocol", "x")));
    events.emit(TelemetryEvent.of("eth.cl.object_stage", 2_000L, Map.of("stage", "import")));
    flush();

    final List<LogRecordData> exported = exporter.requests.stream().flatMap(List::stream).toList();
    assertThat(exported)
        .extracting(LogRecordData::getEventName)
        .containsExactly("eth.cl.context", "eth.cl.object_stage");
    assertThat(exported.get(0).getAttributes().get(AttributeKey.stringKey("eth.cl.protocol")))
        .isEqualTo("x");
    final Attributes stage = exported.get(1).getAttributes();
    assertThat(stage.get(AttributeKey.stringKey("eth.cl.stage"))).isEqualTo("import");
    assertThat(stage.get(CONTEXT_ID_KEY)).isEqualTo("cl-0");
  }

  @Test
  void shouldExportEachExplicitFamilyUnderItsOwnContext() {
    final Set<String> names = Set.of("eth.cl.context", "eth.cl.object_received");
    final TelemetryEventFamily cl =
        new TelemetryEventFamily("cl", "eth.cl", "eth.cl.context", names);
    final TelemetryEventFamily ptc =
        new TelemetryEventFamily("cl-ptc", "eth.cl", "eth.cl.context", names, true);
    final TelemetryEventFamily attestation =
        new TelemetryEventFamily("cl-attestation", "eth.cl", "eth.cl.context", names, true);
    events.close();
    exporter.requests.clear();
    events =
        new OtlpTelemetryEvents(
            List.of(cl, ptc, attestation),
            exporter,
            RESOURCE,
            PROCESS_ID,
            metricsSystem,
            16,
            Duration.ofMillis(100),
            Duration.ofMillis(200));

    events.publishContext(TelemetryEvent.of("eth.cl.context", 1L, Map.of("profile", "cl")));
    events.publishContext(
        TelemetryEvent.of("eth.cl.context", 2L, Map.of("profile", "ptc")).inFamily("cl-ptc"));
    events.emit(
        TelemetryEvent.of("eth.cl.object_received", 3L, Map.of("of", "ptc")).inFamily("cl-ptc"));
    events.emit(TelemetryEvent.of("eth.cl.object_received", 4L, Map.of("of", "cl")));
    // cl-attestation has no context yet, so its events are dropped
    events.emit(
        TelemetryEvent.of("eth.cl.object_received", 5L, Map.of("of", "att"))
            .inFamily("cl-attestation"));
    // nor does a family that isn't enabled get any
    events.emit(TelemetryEvent.of("eth.cl.object_received", 6L, Map.of()).inFamily("other"));
    flush();

    final List<LogRecordData> exported = exporter.requests.stream().flatMap(List::stream).toList();
    assertThat(exported)
        .extracting(
            record -> record.getAttributes().get(AttributeKey.stringKey("eth.cl.profile")),
            record -> record.getAttributes().get(AttributeKey.stringKey("eth.cl.of")),
            record -> record.getAttributes().get(CONTEXT_ID_KEY))
        .containsExactlyInAnyOrder(
            tuple("cl", null, "cl-0"),
            tuple("ptc", null, "cl-ptc-1"),
            tuple(null, "ptc", "cl-ptc-1"),
            tuple(null, "cl", "cl-0"));
  }

  @Test
  void shouldMapEventToOtlpLogRecord() {
    events.publishContext(TelemetryEvent.of("test.context", 1_000L, Map.of()));
    final TimePoint point = new TimePoint(PROCESS_ID, 1_800_000_000_000_000_000L, 42L);
    final Map<String, Object> data = new LinkedHashMap<>();
    data.put("reason", "queue_full");
    data.put("count", 7);
    data.put("big", 1L << 53);
    data.put("late", true);
    data.put("ratio", 0.5);
    data.put("started", Map.of("missing", "not_reached"));
    data.put("received", point);
    final Map<String, Object> reference = new LinkedHashMap<>();
    reference.put("process_id", PROCESS_ID);
    reference.put("id", 3L);
    data.put("members", List.of(reference, List.of("x")));
    events.emit(TelemetryEvent.of("test.a", 5_000L, data).withErrorType("queue_full"));
    flush();

    final LogRecordData record = exporter.requests.get(1).getFirst();
    assertThat(record.getEventName()).isEqualTo("test.a");
    assertThat(record.getTimestampEpochNanos()).isEqualTo(5_000L);
    assertThat(record.getSeverity()).isEqualTo(Severity.INFO);
    assertThat(record.getSeverityText()).isNull();
    assertThat(record.getBodyValue()).isNull();
    assertThat(record.getSpanContext().isValid()).isFalse();

    final Attributes attributes = record.getAttributes();
    assertThat(attributes.get(SCHEMA_VERSION_KEY)).isEqualTo("eth.telemetry/0.6");
    assertThat(attributes.get(CONTEXT_ID_KEY)).isEqualTo("test-0");
    assertThat(attributes.get(MODE_KEY)).isEqualTo("production");
    assertThat(attributes.get(EVENT_SEQ_KEY)).isEqualTo(1L);
    assertThat(attributes.get(ERROR_TYPE_KEY)).isEqualTo("queue_full");
    assertThat(attributes.get(AttributeKey.stringKey("test.reason"))).isEqualTo("queue_full");
    assertThat(attributes.get(AttributeKey.longKey("test.count"))).isEqualTo(7L);
    assertThat(attributes.get(AttributeKey.longKey("test.big"))).isEqualTo(1L << 53);
    assertThat(attributes.get(AttributeKey.booleanKey("test.late"))).isTrue();
    assertThat(attributes.get(AttributeKey.doubleKey("test.ratio"))).isEqualTo(0.5);
    assertThat(attributes.get(AttributeKey.valueKey("test.started")))
        .isEqualTo(Value.of(Map.of("missing", Value.of("not_reached"))));
    final Map<String, Value<?>> received = new LinkedHashMap<>();
    received.put("process_id", Value.of(PROCESS_ID));
    received.put("unix_ns", Value.of("1800000000000000000"));
    received.put("mono_ns", Value.of("42"));
    assertThat(attributes.get(AttributeKey.valueKey("test.received")))
        .isEqualTo(Value.of(received));
    final Map<String, Value<?>> referenceValue = new LinkedHashMap<>();
    referenceValue.put("process_id", Value.of(PROCESS_ID));
    referenceValue.put("id", Value.of(3L));
    assertThat(attributes.get(AttributeKey.valueKey("test.members")))
        .isEqualTo(Value.of(List.of(Value.of(referenceValue), Value.of(List.of(Value.of("x"))))));
    assertThat(attributes.size()).isEqualTo(4 + data.size() + 1);
  }

  @Test
  void shouldNumberEventsInEmissionOrderAndReferenceLatestContext() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.a", 2L, Map.of()));
    events.publishContext(TelemetryEvent.of("test.context", 3L, Map.of()));
    events.emit(TelemetryEvent.of("test.b", 4L, Map.of()));
    flush();

    final List<LogRecordData> data = exporter.requests.getLast();
    assertThat(data).extracting(r -> r.getAttributes().get(EVENT_SEQ_KEY)).containsExactly(1L, 3L);
    assertThat(data)
        .extracting(r -> r.getAttributes().get(CONTEXT_ID_KEY))
        .containsExactly("test-0", "test-2");
  }

  @Test
  void shouldInitialiseHealthCountersAtZero() {
    for (final String event : List.of("test.context", "test.a", "test.b", "unknown")) {
      assertThat(generated(event)).isZero();
      for (final TelemetryEventMetrics.DropReason reason :
          TelemetryEventMetrics.DropReason.values()) {
        assertThat(dropped(event, reason.label)).isZero();
      }
    }
    assertThat(exportErrors()).isZero();
  }

  @Test
  void shouldIgnoreEventsOfFamiliesNotEnabled() {
    events.publishContext(TelemetryEvent.of("other.context", 1L, Map.of()));
    events.emit(TelemetryEvent.of("other.a", 1L, Map.of()));
    flush();

    assertThat(events.isEnabled("test")).isTrue();
    assertThat(events.isEnabled("other")).isFalse();
    assertThat(exporter.requests).isEmpty();
    assertThat(generated("unknown")).isZero();
  }

  @Test
  void shouldDropEventsBeforeContextOrNotRegistered() {
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.unregistered", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.context", 1L, Map.of()));
    events.publishContext(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();

    assertThat(dropped("test.a", "record_invalid")).isEqualTo(2);
    assertThat(dropped("unknown", "record_invalid")).isEqualTo(2);
    assertThat(generated("test.a")).isEqualTo(2);
    assertThat(generated("unknown")).isEqualTo(2);
    assertThat(exporter.requests).hasSize(1);
  }

  @Test
  void shouldDropInvalidAndOversizedRecords() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    final Map<String, Object> withNull = new LinkedHashMap<>();
    withNull.put("x", null);
    events.emit(TelemetryEvent.of("test.a", 1L, withNull));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of("x", new Object())));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of("", "x")));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of("x", Double.NaN)));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of("x", Map.of(1, "x"))));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()).withErrorType(""));

    Object nested = "leaf";
    for (int i = 0; i < TelemetryRecordAttributes.MAX_DEPTH; i++) {
      nested = Map.of("k", nested);
    }
    events.emit(TelemetryEvent.of("test.b", 1L, Map.of("x", nested)));
    events.emit(
        TelemetryEvent.of(
            "test.b",
            1L,
            Map.of("x", "a".repeat(TelemetryRecordAttributes.MAX_STRING_LENGTH + 1))));
    events.emit(
        TelemetryEvent.of(
            "test.b",
            1L,
            Map.of("x", Collections.nCopies(TelemetryRecordAttributes.MAX_VALUES, 1L))));
    final Map<String, Object> tooManyFields = new LinkedHashMap<>();
    IntStream.rangeClosed(0, TelemetryRecordAttributes.MAX_DATA_FIELDS)
        .forEach(i -> tooManyFields.put("f" + i, i));
    events.emit(TelemetryEvent.of("test.b", 1L, tooManyFields));
    flush();

    assertThat(dropped("test.a", "record_invalid")).isEqualTo(6);
    assertThat(dropped("test.b", "record_too_large")).isEqualTo(4);
    assertThat(exporter.requests).hasSize(1);
  }

  @Test
  void shouldAcceptRecordAtTheBounds() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    Object nested = "leaf";
    for (int i = 0; i < TelemetryRecordAttributes.MAX_DEPTH - 1; i++) {
      nested = Map.of("k", nested);
    }
    final Map<String, Object> data = new LinkedHashMap<>();
    data.put("nested", nested);
    data.put("string", "a".repeat(TelemetryRecordAttributes.MAX_STRING_LENGTH));
    IntStream.range(2, TelemetryRecordAttributes.MAX_DATA_FIELDS)
        .forEach(i -> data.put("f" + i, i));
    events.emit(TelemetryEvent.of("test.a", 1L, data));
    flush();

    assertThat(exporter.requests.get(1).getFirst().getAttributes().size())
        .isEqualTo(4 + TelemetryRecordAttributes.MAX_DATA_FIELDS);
    assertThat(dropped("test.a", "record_too_large")).isZero();
  }

  @Test
  void shouldDropAndCountWhenQueueIsFull() {
    events.close();
    events = create(2);
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    // Records keep their places until their export completes. Two records fill a batch, which the
    // processor may export at once, so the export is held to keep the queue full.
    final CompletableResultCode held = new CompletableResultCode();
    exporter.respond(logs -> new Response(held, Acknowledgement.FULL));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.b", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    assertThat(dropped("test.b", "queue_full")).isEqualTo(1);
    assertThat(dropped("test.a", "queue_full")).isEqualTo(1);
    assertThat(generated("test.a")).isEqualTo(3);

    // Exported records free their places in the queue
    exporter.respond(logs -> Response.full());
    held.succeed();
    flush();
    events.emit(TelemetryEvent.of("test.b", 1L, Map.of()));
    flush();
    assertThat(exporter.requests.getLast())
        .extracting(LogRecordData::getEventName)
        .containsExactly("test.b");
    assertThat(dropped("test.b", "queue_full")).isEqualTo(1);
  }

  @Test
  void shouldCountPartialRejectionAgainstSingleEvent() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.acknowledged(Acknowledgement.rejected(1, "bad")));
    IntStream.range(0, 10).forEach(i -> events.emit(TelemetryEvent.of("test.a", 1L, Map.of())));
    flush();

    assertThat(generated("test.a")).isEqualTo(10);
    assertThat(dropped("test.a", "export_rejected")).isEqualTo(1);
    assertThat(exportErrors()).isZero();
    // A partial success completes the request: no retry and no context announcement
    assertThat(exporter.requests).hasSize(2);
  }

  @Test
  void shouldCountAllRejectedWithoutFailedCall() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.acknowledged(Acknowledgement.rejected(logs.size(), "")));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();

    assertThat(dropped("test.a", "export_rejected")).isEqualTo(2);
    assertThat(exportErrors()).isZero();
  }

  @Test
  void shouldAttributeAmbiguousRejectionToUnknown() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.acknowledged(Acknowledgement.rejected(1, "")));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.b", 1L, Map.of()));
    flush();

    assertThat(dropped("unknown", "export_rejected")).isEqualTo(1);
    assertThat(dropped("test.a", "export_rejected")).isZero();
    assertThat(dropped("test.b", "export_rejected")).isZero();
  }

  @Test
  void shouldTreatWarningAsFullAcknowledgement() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.acknowledged(Acknowledgement.rejected(0, "slow down")));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();

    assertThat(dropped("test.a", "export_rejected")).isZero();
    assertThat(exportErrors()).isZero();
  }

  @Test
  void shouldCountInvalidAcknowledgementAsFailedCall() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.acknowledged(Acknowledgement.rejected(logs.size() + 1, "")));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();
    exporter.respond(logs -> Response.acknowledged(Acknowledgement.rejected(-1, "")));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();
    exporter.respond(logs -> Response.acknowledged(Acknowledgement.INVALID));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();

    assertThat(dropped("test.a", "export_failed")).isEqualTo(3);
    assertThat(dropped("test.a", "export_rejected")).isZero();
    // Three data calls, and two context announcements after the first two failures
    assertThat(exportErrors()).isEqualTo(5);
  }

  @Test
  void shouldCountFailedCallOnceAndAnnounceContextBeforeNextRecords() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of("network", "devnet")));
    final LogRecordData context = exporter.requests.getFirst().getFirst();

    exporter.respond(logs -> Response.failed());
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.b", 1L, Map.of()));
    flush();
    assertThat(exportErrors()).isEqualTo(1);
    assertThat(dropped("test.a", "export_failed")).isEqualTo(1);
    assertThat(dropped("test.b", "export_failed")).isEqualTo(1);

    exporter.respond(logs -> Response.full());
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();

    // The context goes again, alone and unchanged, before the next records
    assertThat(exporter.requests).hasSize(4);
    final LogRecordData announced = exporter.requests.get(2).getFirst();
    assertThat(exporter.requests.get(2)).hasSize(1);
    assertThat(announced.getEventName()).isEqualTo("test.context");
    assertThat(announced.getAttributes()).isEqualTo(context.getAttributes());
    assertThat(announced.getTimestampEpochNanos()).isEqualTo(context.getTimestampEpochNanos());
    assertThat(exporter.requests.get(3))
        .extracting(LogRecordData::getEventName)
        .containsExactly("test.a");
    assertThat(generated("test.context")).isEqualTo(1);

    // Once acknowledged, it is not announced again
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();
    assertThat(exporter.requests).hasSize(5);
  }

  @Test
  void shouldExportRecordsOnlyAfterContextAnnouncementCompletes() {
    final CompletableResultCode contextResult = new CompletableResultCode();
    exporter.respond(logs -> new Response(contextResult, Acknowledgement.FULL));
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.full());
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();

    // The records wait for the context still in flight
    assertThat(exporter.requests).hasSize(1);

    contextResult.succeed();
    assertThat(exporter.requests).hasSize(2);
    assertThat(exporter.requests.get(1))
        .extracting(LogRecordData::getEventName)
        .containsExactly("test.a");
    // The context was announced once, and is not announced again
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();
    assertThat(exporter.requests).hasSize(3);
  }

  @Test
  void shouldAnnounceContextAgainWhenRecordsFailWhileItWasInFlight() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    // Records A stay in flight
    final CompletableResultCode recordsA = new CompletableResultCode();
    exporter.respond(logs -> new Response(recordsA, Acknowledgement.FULL));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();
    // Records B fail, so the context is due again
    exporter.respond(logs -> Response.failed());
    events.emit(TelemetryEvent.of("test.b", 1L, Map.of()));
    flush();
    // The context announcement stays in flight while records A fail
    final CompletableResultCode announcement = new CompletableResultCode();
    exporter.respond(logs -> new Response(announcement, Acknowledgement.FULL));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();
    exporter.respond(logs -> Response.full());
    recordsA.fail();
    announcement.succeed();
    // The context is still due: it is announced before the next records
    events.emit(TelemetryEvent.of("test.b", 1L, Map.of()));
    flush();

    assertThat(exporter.requests)
        .extracting(request -> request.getFirst().getEventName())
        .containsExactly(
            "test.context", "test.a", "test.b", "test.context", "test.a", "test.context", "test.b");
  }

  @Test
  void shouldExportDeferredRecordsBeforeShuttingDownTheExporter() {
    // An exporter of its own, as closing the default instance shuts its exporter down
    final RecordingExporter exporter = new RecordingExporter();
    events.close();
    events =
        new OtlpTelemetryEvents(
            List.of(FAMILY),
            exporter,
            RESOURCE,
            PROCESS_ID,
            metricsSystem,
            16,
            Duration.ofMillis(100),
            Duration.ofSeconds(5),
            NO_SCHEDULED_EXPORT);
    final CompletableResultCode contextResult = new CompletableResultCode();
    exporter.respond(logs -> new Response(contextResult, Acknowledgement.FULL));
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.full());
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();
    // The context is acknowledged while the node is shutting down
    final CompletableFuture<Void> acknowledged =
        CompletableFuture.runAsync(
            contextResult::succeed, CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS));
    events.close();

    assertThat(exporter.requests)
        .extracting(request -> request.getFirst().getEventName())
        .containsExactly("test.context", "test.a");
    assertThat(acknowledged).succeedsWithin(Duration.ofSeconds(5));
    assertThat(exporter.exportsAfterShutdown).hasValue(0);
    assertThat(dropped("test.a", "shutdown")).isZero();
  }

  @Test
  void shouldNotSendDeferredRecordsAfterShutdownDeadline() {
    final CompletableResultCode contextResult = new CompletableResultCode();
    exporter.respond(logs -> new Response(contextResult, Acknowledgement.FULL));
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.full());
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();
    events.close();
    contextResult.succeed();

    assertThat(exporter.requests).hasSize(1);
    assertThat(exporter.exportsAfterShutdown).hasValue(0);
    // Counted once, as a shutdown drop, not as a failed export
    assertThat(dropped("test.a", "shutdown")).isEqualTo(1);
    assertThat(dropped("test.a", "export_failed")).isZero();
    assertThat(exportErrors()).isZero();
  }

  @Test
  void shouldDropRecordsUnsentWhileTheirContextIsNotAcknowledged() {
    exporter.respond(logs -> Response.failed());
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();

    // Only the two context announcements were sent
    assertThat(exporter.requests)
        .extracting(request -> request.getFirst().getEventName())
        .containsExactly("test.context", "test.context");
    assertThat(dropped("test.a", "export_failed")).isEqualTo(1);
    assertThat(exportErrors()).isEqualTo(2);

    // Once the context is acknowledged, records follow it
    exporter.respond(logs -> Response.full());
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();
    assertThat(exporter.requests)
        .extracting(request -> request.getFirst().getEventName())
        .containsExactly("test.context", "test.context", "test.context", "test.a");
    assertThat(dropped("test.a", "export_failed")).isEqualTo(1);
  }

  @Test
  void shouldDropRecordsUnsentWhenTheirContextIsRejected() {
    exporter.respond(logs -> Response.acknowledged(Acknowledgement.rejected(1, "")));
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();

    assertThat(exporter.requests)
        .extracting(request -> request.getFirst().getEventName())
        .containsOnly("test.context");
    assertThat(dropped("test.a", "export_failed")).isEqualTo(1);
    assertThat(exportErrors()).isZero();
  }

  @Test
  void shouldAccountForRecordsExportedAfterTheProcessorStoppedWaiting() {
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    final CompletableResultCode slow = new CompletableResultCode();
    exporter.respond(logs -> new Response(slow, Acknowledgement.FULL));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    // The processor gives up waiting, and clears its batch
    flush();
    slow.fail();

    assertThat(dropped("test.a", "export_failed")).isEqualTo(1);
    assertThat(exportErrors()).isEqualTo(1);
  }

  @Test
  void shouldLabelUnregisteredContextNamesAsUnknown() {
    events.publishContext(TelemetryEvent.of("test.unregistered", 1L, Map.of()));

    assertThat(generated("unknown")).isEqualTo(1);
    assertThat(dropped("unknown", "record_invalid")).isEqualTo(1);
    assertThat(exporter.requests).isEmpty();
  }

  @Test
  void shouldKeepAnnouncingRejectedContext() {
    exporter.respond(logs -> Response.acknowledged(Acknowledgement.rejected(1, "")));
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.full());
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    flush();

    assertThat(exporter.requests).hasSize(3);
    assertThat(exporter.requests.get(1).getFirst().getEventName()).isEqualTo("test.context");
    assertThat(exportErrors()).isZero();
    // A retained context is not dropped while it can still be announced
    assertThat(dropped("test.context", "export_rejected")).isZero();
    events.close();
    assertThat(dropped("test.context", "shutdown")).isZero();
  }

  @Test
  void shouldCountUnexportedRecordsAndContextAtShutdown() {
    exporter.respond(logs -> Response.failed());
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));
    exporter.respond(logs -> Response.pending());
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    events.emit(TelemetryEvent.of("test.a", 1L, Map.of()));
    events.close();
    events.emit(TelemetryEvent.of("test.b", 1L, Map.of()));
    events.publishContext(TelemetryEvent.of("test.context", 1L, Map.of()));

    assertThat(dropped("test.a", "shutdown")).isEqualTo(2);
    assertThat(dropped("test.b", "shutdown")).isEqualTo(1);
    assertThat(dropped("test.context", "shutdown")).isEqualTo(2);
    assertThat(generated("test.context")).isEqualTo(2);
  }

  @Test
  void shouldCreateNothingWhenNoFamilyIsEnabled() {
    final MetricsSystem metrics = mock(MetricsSystem.class);
    // No OTEL_* settings are read, no SDK is created and no counters are registered
    assertThat(OtlpTelemetryEvents.create(Set.of(), false, "teku-bn", metrics))
        .isSameAs(TelemetryEvents.NOOP);
    verifyNoInteractions(metrics);
  }

  @Test
  void shouldReportMonotonicTimeOfThisProcess() {
    final TimePoint first = events.now();
    final TimePoint second = events.now();
    assertThat(first.processId()).isEqualTo(PROCESS_ID);
    assertThat(first.monoNanos()).isNotNegative();
    assertThat(second.monoNanos()).isGreaterThanOrEqualTo(first.monoNanos());
    assertThat(first.unixNanos())
        .isCloseTo(
            TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis()),
            Offset.offset(TimeUnit.SECONDS.toNanos(5)));
  }

  /**
   * Flushes the batch processor: once this returns, every record emitted before has been passed to
   * the exporter. The SDK completes a flush before clearing it, so a flush requested straight after
   * another can be handed the previous, completed result, or a completed placeholder, without
   * exporting anything. A result not yet complete when returned can only be this flush, as the
   * previous one completed before it was requested, so a completed one is requested again until the
   * processor has cleared the previous flush. A flush that does not complete fails the test rather
   * than letting it go on to check records not yet exported.
   */
  private void flush() {
    final long deadline = System.nanoTime() + FLUSH_TIMEOUT.toNanos();
    CompletableResultCode result = events.flush();
    while (result.isDone()) {
      assertThat(System.nanoTime() - deadline).describedAs("flush requested in time").isNegative();
      Thread.onSpinWait();
      result = events.flush();
    }
    assertThat(result.join(FLUSH_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).isDone())
        .describedAs("flush completed in time")
        .isTrue();
  }

  private long generated(final String event) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.TELEMETRY_EVENTS, "generated_total", event);
  }

  private long dropped(final String event, final String reason) {
    return metricsSystem.getLabelledCounterValue(
        TekuMetricCategory.TELEMETRY_EVENTS, "dropped_total", event, reason);
  }

  private long exportErrors() {
    return metricsSystem.getCounterValue(
        TekuMetricCategory.TELEMETRY_EVENTS, "export_errors_total");
  }

  private record Response(CompletableResultCode result, Acknowledgement acknowledgement) {
    static Response full() {
      return new Response(CompletableResultCode.ofSuccess(), Acknowledgement.FULL);
    }

    static Response acknowledged(final Acknowledgement acknowledgement) {
      return new Response(CompletableResultCode.ofSuccess(), acknowledgement);
    }

    static Response failed() {
      return new Response(CompletableResultCode.ofFailure(), null);
    }

    static Response pending() {
      return new Response(new CompletableResultCode(), null);
    }
  }

  /** Records each export call, answering as an OTLP exporter with a response-aware sender. */
  private static class RecordingExporter implements LogRecordExporter {
    private final List<List<LogRecordData>> requests =
        Collections.synchronizedList(new ArrayList<>());
    private volatile boolean shutdown;
    private final AtomicInteger exportsAfterShutdown = new AtomicInteger();
    private volatile Function<Collection<LogRecordData>, Response> responder =
        logs -> Response.full();

    void respond(final Function<Collection<LogRecordData>, Response> responder) {
      this.responder = responder;
    }

    @Override
    public CompletableResultCode export(final Collection<LogRecordData> logs) {
      if (shutdown) {
        exportsAfterShutdown.incrementAndGet();
      }
      requests.add(List.copyOf(logs));
      final Response response = responder.apply(logs);
      if (response.acknowledgement() != null) {
        OtlpAcknowledgements.current().acknowledge(response.acknowledgement());
      }
      return response.result();
    }

    @Override
    public CompletableResultCode flush() {
      return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
      shutdown = true;
      return CompletableResultCode.ofSuccess();
    }
  }
}
