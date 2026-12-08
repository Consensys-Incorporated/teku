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

import static tech.pegasys.teku.infrastructure.telemetry.TelemetryEventMetrics.UNKNOWN_EVENT;

import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.logs.LogRecordBuilder;
import io.opentelemetry.api.logs.Severity;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.logs.LogLimits;
import io.opentelemetry.sdk.logs.LogRecordProcessor;
import io.opentelemetry.sdk.logs.ReadWriteLogRecord;
import io.opentelemetry.sdk.logs.SdkLoggerProvider;
import io.opentelemetry.sdk.logs.data.LogRecordData;
import io.opentelemetry.sdk.logs.export.BatchLogRecordProcessor;
import io.opentelemetry.sdk.logs.export.LogRecordExporter;
import io.opentelemetry.sdk.resources.Resource;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.hyperledger.besu.plugin.services.MetricsSystem;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.telemetry.OtlpAcknowledgements.Acknowledgement;
import tech.pegasys.teku.infrastructure.telemetry.OtlpAcknowledgements.Capture;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryEventMetrics.DropReason;
import tech.pegasys.teku.infrastructure.telemetry.TelemetryRecordAttributes.InvalidRecordException;
import tech.pegasys.teku.infrastructure.version.VersionProvider;

/**
 * Exports telemetry events as OTLP log records, mapped as the {@code eth.telemetry/0.6} contract
 * requires.
 *
 * <ul>
 *   <li>The resource carries {@code eth.node.id}, {@code service.name} and a {@code
 *       service.instance.id} generated for this process.
 *   <li>Each record has the event name as its EventName, the source time as its Timestamp, INFO
 *       severity, no body, the {@code eth.telemetry.*} envelope attributes, each data field as a
 *       {@code <family>.<key>} attribute with nested structure kept, and an optional {@code
 *       error.type}.
 * </ul>
 *
 * <p>Records are batched by the SDK's {@link BatchLogRecordProcessor} on its own thread. At most
 * {@link #MAX_QUEUED} wait to be exported; beyond that, records are dropped and counted, so a slow
 * or absent collector never blocks a caller. Each export call's OTLP acknowledgement is read by
 * {@link OtlpAcknowledgements} so that partial rejections are counted.
 */
public final class OtlpTelemetryEvents implements TelemetryEvents {

  private static final Logger LOG = LogManager.getLogger();

  static final String SCOPE_NAME = "teku.eth.telemetry";

  static final int MAX_QUEUED = 16_384;
  private static final int MAX_EXPORT_BATCH = 512;
  private static final Duration SCHEDULE_DELAY = Duration.ofSeconds(1);
  static final Duration SHUTDOWN_TIMEOUT = Duration.ofSeconds(10);

  private final String processId;
  private final Clock clock = Clock.systemUTC();
  private final long monotonicOrigin = System.nanoTime();
  private final AtomicLong sequence = new AtomicLong();
  private final Map<String, TelemetryEventFamily> families;
  private final int maxQueued;
  private final Duration shutdownTimeout;
  private final Duration processorTimeout;
  private final AtomicLong queued = new AtomicLong();
  private final Map<String, AtomicLong> inFlightByEvent;
  private final TelemetryEventMetrics metrics;
  private final AccountingExporter exporter;
  private final SdkLoggerProvider provider;
  private final Supplier<LogRecordBuilder> records;
  private final ContextCapture contextCapture = new ContextCapture();
  private final SdkLoggerProvider contextProvider;
  private final Supplier<LogRecordBuilder> contextRecords;
  private final AtomicBoolean closed = new AtomicBoolean();
  private final AtomicBoolean warnedOfMissingContext = new AtomicBoolean();

  // Guards the export accounting and the retained contexts
  private final Object lock = new Object();
  private final Map<String, RetainedContext> contexts = new HashMap<>();
  private final Map<String, String> contextIds = new HashMap<>();
  private boolean finalised;
  private boolean warnedOfFailure;
  private long failedRecordExports;

  OtlpTelemetryEvents(
      final Collection<TelemetryEventFamily> families,
      final LogRecordExporter exporter,
      final Map<String, String> resourceAttributes,
      final String processId,
      final MetricsSystem metricsSystem,
      final int maxQueued,
      final Duration exportTimeout,
      final Duration shutdownTimeout) {
    this(
        families,
        exporter,
        resourceAttributes,
        processId,
        metricsSystem,
        maxQueued,
        exportTimeout,
        shutdownTimeout,
        SCHEDULE_DELAY);
  }

  /**
   * As above, with the delay after which the batch processor exports a part-filled batch. Tests set
   * it beyond their duration so that records are exported only by a flush or a full batch.
   */
  OtlpTelemetryEvents(
      final Collection<TelemetryEventFamily> families,
      final LogRecordExporter exporter,
      final Map<String, String> resourceAttributes,
      final String processId,
      final MetricsSystem metricsSystem,
      final int maxQueued,
      final Duration exportTimeout,
      final Duration shutdownTimeout,
      final Duration scheduleDelay) {
    this.processId = processId;
    this.shutdownTimeout = shutdownTimeout;
    // A batch can take two export calls: a context announcement, then its records
    this.processorTimeout = exportTimeout.multipliedBy(2);
    this.families =
        families.stream()
            .collect(Collectors.toUnmodifiableMap(TelemetryEventFamily::selector, f -> f));
    this.maxQueued = maxQueued;
    final Set<String> eventNames =
        families.stream()
            .flatMap(family -> family.eventNames().stream())
            .collect(Collectors.toUnmodifiableSet());
    this.inFlightByEvent =
        eventNames.stream().collect(Collectors.toUnmodifiableMap(n -> n, n -> new AtomicLong()));
    this.metrics = new TelemetryEventMetrics(metricsSystem, eventNames);
    this.exporter = new AccountingExporter(exporter);

    final Resource resource = resource(resourceAttributes, processId);
    final LogLimits limits =
        LogLimits.builder()
            .setMaxNumberOfAttributes(TelemetryRecordAttributes.MAX_ATTRIBUTES)
            .setMaxAttributeValueLength(Integer.MAX_VALUE)
            .build();
    provider =
        SdkLoggerProvider.builder()
            .setResource(resource)
            .setLogLimits(() -> limits)
            .addLogRecordProcessor(
                BatchLogRecordProcessor.builder(this.exporter)
                    .setMaxQueueSize(maxQueued)
                    .setMaxExportBatchSize(Math.min(MAX_EXPORT_BATCH, maxQueued))
                    .setScheduleDelay(scheduleDelay)
                    .setExporterTimeout(processorTimeout)
                    .build())
            .build();
    records = scope(provider);
    contextProvider =
        SdkLoggerProvider.builder()
            .setResource(resource)
            .setLogLimits(() -> limits)
            .addLogRecordProcessor(contextCapture)
            .build();
    contextRecords = scope(contextProvider);
  }

  /**
   * Starts exporting the given families, and the {@link TelemetryHeartbeat} family when enabled,
   * configured by the standard {@code OTEL_*} environment variables. Returns {@link
   * TelemetryEvents#NOOP}, without reading the environment, when nothing is enabled.
   *
   * @throws InvalidConfigurationException for an unknown family or invalid export settings
   */
  public static TelemetryEvents create(
      final Set<String> familySelectors,
      final boolean heartbeatEnabled,
      final String defaultServiceName,
      final MetricsSystem metricsSystem) {
    if (familySelectors.isEmpty() && !heartbeatEnabled) {
      return NOOP;
    }
    final List<TelemetryEventFamily> families = new ArrayList<>();
    if (heartbeatEnabled) {
      families.add(TelemetryHeartbeat.FAMILY);
    }
    for (final String selector : familySelectors) {
      families.add(
          TelemetryEventFamilies.find(selector)
              .orElseThrow(
                  () ->
                      new InvalidConfigurationException(
                          "Unknown telemetry event family " + selector)));
    }
    final OtlpLogsSettings settings;
    try {
      settings = OtlpLogsSettings.fromEnvironment(defaultServiceName);
    } catch (final IllegalArgumentException e) {
      throw new InvalidConfigurationException(
          "Invalid telemetry event export configuration: " + e.getMessage());
    }
    if (settings.ignoredInstanceId()) {
      LOG.warn(
          "Ignoring the service.instance.id in OTEL_RESOURCE_ATTRIBUTES: telemetry events use a"
              + " new identifier for each process");
    }
    final String processId = UUID.randomUUID().toString();
    LOG.info(
        "Exporting telemetry events {} as {} {}, process {}, using {}",
        families.stream().map(TelemetryEventFamily::selector).toList(),
        settings.serviceName(),
        settings.nodeId(),
        processId,
        settings);
    return new OtlpTelemetryEvents(
        families,
        settings.createExporter(
            OtlpAcknowledgements.componentLoader(OtlpTelemetryEvents.class.getClassLoader())),
        settings.resourceAttributes(),
        processId,
        metricsSystem,
        MAX_QUEUED,
        settings.timeout(),
        SHUTDOWN_TIMEOUT);
  }

  private static Resource resource(final Map<String, String> attributes, final String processId) {
    // No service.version: the eth.telemetry registry doesn't declare it, so a live check reports
    // it as a violation. The instrumentation scope and contexts carry Teku's version.
    final AttributesBuilder builder = Attributes.builder();
    attributes.forEach(builder::put);
    builder.put(OtlpLogsSettings.SERVICE_INSTANCE_ID_ATTRIBUTE, processId);
    return Resource.create(builder.build());
  }

  /** The records of this instrumentation scope, from the given provider. */
  private static Supplier<LogRecordBuilder> scope(final SdkLoggerProvider provider) {
    return provider
            .loggerBuilder(SCOPE_NAME)
            .setInstrumentationVersion(VersionProvider.IMPLEMENTATION_VERSION)
            .build()
        ::logRecordBuilder;
  }

  @Override
  public boolean isEnabled(final String family) {
    return families.containsKey(family);
  }

  @Override
  public TimePoint now() {
    final Instant now = clock.instant();
    return new TimePoint(
        processId,
        TimeUnit.SECONDS.toNanos(now.getEpochSecond()) + now.getNano(),
        System.nanoTime() - monotonicOrigin);
  }

  @Override
  public void publishContext(final TelemetryEvent context) {
    final TelemetryEventFamily family = familyOf(context);
    if (family == null) {
      return;
    }
    final String event = context.name();
    // Only registered names become metric labels
    final String label = family.eventNames().contains(event) ? event : UNKNOWN_EVENT;
    metrics.generated(label);
    final long seq = sequence.getAndIncrement();
    if (closed.get()) {
      metrics.dropped(label, DropReason.SHUTDOWN, 1);
      return;
    }
    if (!event.equals(family.contextEventName())) {
      LOG.warn("Telemetry event {} is not the context event of {}", event, family.selector());
      metrics.dropped(label, DropReason.RECORD_INVALID, 1);
      return;
    }
    final String contextId = family.selector() + "-" + seq;
    final LogRecordData record;
    try {
      final Attributes attributes = TelemetryRecordAttributes.of(family, contextId, seq, context);
      synchronized (contextCapture) {
        newRecord(contextRecords, context, attributes).emit();
        record = contextCapture.take();
      }
    } catch (final InvalidRecordException e) {
      LOG.warn("Dropping telemetry context {}: {}", event, e.getMessage());
      metrics.dropped(event, e.reason(), 1);
      return;
    }
    if (record == null) {
      // The context provider was shut down by a concurrent close
      metrics.dropped(event, DropReason.SHUTDOWN, 1);
      return;
    }
    final RetainedContext retained = new RetainedContext(event, record);
    synchronized (lock) {
      final RetainedContext previous = contexts.put(family.selector(), retained);
      if (previous != null && !previous.acknowledged) {
        metrics.dropped(previous.event, DropReason.OTHER, 1);
      }
      contextIds.put(family.selector(), contextId);
    }
    exporter.announce(retained);
  }

  @Override
  public void emit(final TelemetryEvent event) {
    final TelemetryEventFamily family = familyOf(event);
    if (family == null) {
      return;
    }
    final String name = event.name();
    final boolean registered =
        family.eventNames().contains(name) && !name.equals(family.contextEventName());
    final String label = registered ? name : UNKNOWN_EVENT;
    metrics.generated(label);
    final long seq = sequence.getAndIncrement();
    if (!registered) {
      metrics.dropped(label, DropReason.RECORD_INVALID, 1);
      return;
    }
    final String contextId;
    synchronized (lock) {
      contextId = contextIds.get(family.selector());
    }
    if (contextId == null) {
      if (warnedOfMissingContext.compareAndSet(false, true)) {
        LOG.warn("Dropping telemetry events of {} emitted before its context", family.selector());
      }
      metrics.dropped(name, DropReason.RECORD_INVALID, 1);
      return;
    }
    final Attributes attributes;
    try {
      attributes = TelemetryRecordAttributes.of(family, contextId, seq, event);
    } catch (final InvalidRecordException e) {
      LOG.debug("Dropping telemetry event {}: {}", name, e.getMessage());
      metrics.dropped(name, e.reason(), 1);
      return;
    }
    if (queued.incrementAndGet() > maxQueued) {
      queued.decrementAndGet();
      metrics.dropped(name, DropReason.QUEUE_FULL, 1);
      return;
    }
    inFlightByEvent.get(name).incrementAndGet();
    if (closed.get()) {
      release(name, 1);
      metrics.dropped(name, DropReason.SHUTDOWN, 1);
      return;
    }
    newRecord(records, event, attributes).emit();
  }

  private static LogRecordBuilder newRecord(
      final Supplier<LogRecordBuilder> records,
      final TelemetryEvent event,
      final Attributes attributes) {
    // The root context keeps events independent of any active span and of trace sampling
    return records
        .get()
        .setContext(Context.root())
        .setEventName(event.name())
        .setTimestamp(event.timestampUnixNanos(), TimeUnit.NANOSECONDS)
        .setSeverity(Severity.INFO)
        .setAllAttributes(attributes);
  }

  /**
   * The enabled family of the event: the one it names, or else the one whose namespace it is in,
   * such as cl's eth.cl for eth.cl.context. Null when that family isn't enabled.
   */
  private TelemetryEventFamily familyOf(final TelemetryEvent event) {
    if (event.family().isPresent()) {
      final TelemetryEventFamily family = families.get(event.family().get());
      return family != null && event.name().startsWith(family.attributePrefix()) ? family : null;
    }
    TelemetryEventFamily found = null;
    for (final TelemetryEventFamily family : families.values()) {
      if (!family.explicit()
          && event.name().startsWith(family.attributePrefix())
          && (found == null || family.namespace().length() > found.namespace().length())) {
        found = family;
      }
    }
    return found;
  }

  /** The selector of the family an exported record is of, from its context id. */
  private static String familySelectorOf(final LogRecordData log) {
    final String contextId = log.getAttributes().get(TelemetryRecordAttributes.CONTEXT_ID_KEY);
    if (contextId == null || contextId.lastIndexOf('-') < 0) {
      return "";
    }
    // a context id is the family's selector, a dash and the context record's sequence number
    return contextId.substring(0, contextId.lastIndexOf('-'));
  }

  /** Exports what is queued and stops, counting records not exported in time as dropped. */
  @Override
  public void close() {
    if (!closed.compareAndSet(false, true)) {
      return;
    }
    // Drains the batch processor; its exporter then announces any unacknowledged context
    provider.shutdown().join(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS);
    // Past the deadline, records still waiting on a context are not sent: they are counted below
    exporter.stop();
    contextProvider.shutdown();
    synchronized (lock) {
      finalised = true;
      inFlightByEvent.forEach(
          (event, count) -> {
            final long lost = count.getAndSet(0);
            if (lost > 0) {
              metrics.dropped(event, DropReason.SHUTDOWN, lost);
            }
          });
      contexts.values().stream()
          .filter(context -> !context.acknowledged)
          .forEach(context -> metrics.dropped(context.event, DropReason.SHUTDOWN, 1));
    }
  }

  /** Exports queued records now; for tests. */
  CompletableResultCode flush() {
    return provider.forceFlush();
  }

  private void release(final String event, final long count) {
    queued.addAndGet(-count);
    final AtomicLong inFlight = inFlightByEvent.get(event);
    if (inFlight != null) {
      inFlight.addAndGet(-count);
    }
  }

  /** A published context, kept so it can be announced again after an export failure. */
  private static final class RetainedContext {
    private final String event;
    private final LogRecordData record;
    private boolean acknowledged;
    private boolean pending = true;
    // Completes once the announcement in flight, if any, has been accounted for
    private CompletableResultCode announcing;
    // The failed record exports counted when the announcement in flight started
    private long failuresAtAnnouncement;

    private RetainedContext(final String event, final LogRecordData record) {
      this.event = event;
      this.record = record;
    }
  }

  /** Takes the record a context logger emits, rather than queueing it. */
  private static final class ContextCapture implements LogRecordProcessor {
    private LogRecordData captured;

    @Override
    public void onEmit(final Context context, final ReadWriteLogRecord logRecord) {
      captured = logRecord.toLogRecordData();
    }

    LogRecordData take() {
      final LogRecordData record = captured;
      captured = null;
      return record;
    }
  }

  /**
   * Counts the outcome of each export call: failed calls, records rejected by a partial success,
   * and records lost with a failed call. Before exporting records, announces any context not yet
   * acknowledged since the last failure, in its own request.
   */
  private final class AccountingExporter implements LogRecordExporter {
    private final LogRecordExporter delegate;
    // Record exports waiting on a context announcement
    private final Set<CompletableResultCode> deferred = ConcurrentHashMap.newKeySet();
    // Guards stopping, so that no export call starts once the exporter is shutting down
    private final Object sendLock = new Object();
    private boolean stopping;

    private AccountingExporter(final LogRecordExporter delegate) {
      this.delegate = delegate;
    }

    /**
     * Exports records once any context announcement in flight or due has completed, so that a
     * context reaches the collector before the records referencing it.
     */
    @Override
    public CompletableResultCode export(final Collection<LogRecordData> logs) {
      // The batch processor clears its batch once this returns, while the records are still
      // needed to account for the export when it completes
      final List<LogRecordData> records = List.copyOf(logs);
      final List<CompletableResultCode> announcements = announcePending();
      if (announcements.stream().allMatch(CompletableResultCode::isDone)) {
        return exportRecords(records);
      }
      final CompletableResultCode result = new CompletableResultCode();
      deferred.add(result);
      result.whenComplete(() -> deferred.remove(result));
      CompletableResultCode.ofAll(announcements)
          .whenComplete(
              () -> {
                final CompletableResultCode exported = exportRecords(records);
                exported.whenComplete(
                    () -> {
                      if (exported.isSuccess()) {
                        result.succeed();
                      } else {
                        result.fail();
                      }
                    });
              });
      return result;
    }

    /**
     * Exports the records whose family context has been acknowledged. Records of a family whose
     * context never was would reference a context the collector does not have: they are dropped as
     * {@code export_failed}, unsent.
     */
    private CompletableResultCode exportRecords(final List<LogRecordData> records) {
      final List<LogRecordData> available = new ArrayList<>(records.size());
      final Map<String, Long> unavailable = new HashMap<>();
      synchronized (lock) {
        for (final LogRecordData record : records) {
          final String event = eventOf(record);
          final RetainedContext context = contexts.get(familySelectorOf(record));
          if (context != null && !context.acknowledged) {
            unavailable.merge(event, 1L, Long::sum);
          } else {
            available.add(record);
          }
        }
        if (!unavailable.isEmpty() && !finalised) {
          unavailable.forEach(
              (event, count) -> {
                release(event, count);
                metrics.dropped(event, DropReason.EXPORT_FAILED, count);
              });
        }
      }
      if (available.isEmpty()) {
        return CompletableResultCode.ofFailure();
      }
      return sendRecords(available);
    }

    private CompletableResultCode sendRecords(final List<LogRecordData> logs) {
      final Capture capture = new Capture();
      final CompletableResultCode result = send(capture, logs);
      if (result == null) {
        // Not sent: the records stay in flight and are counted as shutdown drops
        return CompletableResultCode.ofFailure();
      }
      result.whenComplete(() -> onExported(logs, result.isSuccess(), capture.acknowledgement()));
      return result;
    }

    /** Stops export calls; one already started has returned once this does. */
    private void stop() {
      synchronized (sendLock) {
        stopping = true;
      }
    }

    /**
     * Starts an export call, or returns null once stopping. The SDK exporter only queues the
     * request here, so holding the lock does not wait on the network.
     */
    private CompletableResultCode send(
        final Capture capture, final Collection<LogRecordData> logs) {
      synchronized (sendLock) {
        if (stopping) {
          return null;
        }
        try {
          return OtlpAcknowledgements.capture(capture, () -> delegate.export(logs));
        } catch (final RuntimeException e) {
          return CompletableResultCode.ofExceptionalFailure(e);
        }
      }
    }

    private void onExported(
        final Collection<LogRecordData> logs,
        final boolean success,
        final Acknowledgement acknowledgement) {
      final Map<String, Long> byEvent =
          logs.stream()
              .collect(Collectors.groupingBy(OtlpTelemetryEvents::eventOf, Collectors.counting()));
      synchronized (lock) {
        if (finalised) {
          return;
        }
        byEvent.forEach(OtlpTelemetryEvents.this::release);
        if (!success || (acknowledgement != null && !acknowledgement.isValidFor(logs.size()))) {
          metrics.exportFailed();
          byEvent.forEach(
              (event, count) -> metrics.dropped(event, DropReason.EXPORT_FAILED, count));
          failedRecordExports++;
          contexts.values().forEach(context -> context.pending = true);
          if (!warnedOfFailure) {
            warnedOfFailure = true;
            LOG.warn(
                "Could not export {} telemetry event records; further failures are counted in"
                    + " telemetry_events_export_errors_total",
                logs.size());
          }
          return;
        }
        if (acknowledgement != null && acknowledgement.rejected() > 0) {
          // OTLP reports a count, not which records: attribute it only when unambiguous
          final String event =
              byEvent.size() == 1 ? byEvent.keySet().iterator().next() : UNKNOWN_EVENT;
          metrics.dropped(event, DropReason.EXPORT_REJECTED, acknowledgement.rejected());
          LOG.debug(
              "Collector rejected {} of {} telemetry event records: {}",
              acknowledgement.rejected(),
              logs.size(),
              acknowledgement.message());
        } else if (acknowledgement != null && !acknowledgement.message().isEmpty()) {
          LOG.debug("Collector warning on telemetry export: {}", acknowledgement.message());
        }
      }
    }

    /** Starts announcing each pending context, returning the announcements in flight. */
    private List<CompletableResultCode> announcePending() {
      final List<RetainedContext> pending;
      synchronized (lock) {
        pending =
            contexts.values().stream()
                .filter(context -> context.pending || context.announcing != null)
                .toList();
      }
      return pending.stream().map(this::announce).toList();
    }

    /**
     * Sends a context alone, or returns the announcement already in flight. It stays pending until
     * a request with it is fully acknowledged with no failed record export since it was sent.
     */
    private CompletableResultCode announce(final RetainedContext context) {
      final CompletableResultCode announced;
      synchronized (lock) {
        if (context.announcing != null) {
          return context.announcing;
        }
        if (!context.pending || finalised) {
          return CompletableResultCode.ofSuccess();
        }
        announced = new CompletableResultCode();
        context.announcing = announced;
        context.failuresAtAnnouncement = failedRecordExports;
      }
      final Capture capture = new Capture();
      final CompletableResultCode result = send(capture, List.of(context.record));
      if (result == null) {
        synchronized (lock) {
          context.announcing = null;
        }
        announced.succeed();
        return announced;
      }
      result.whenComplete(
          () -> {
            final Acknowledgement acknowledgement = capture.acknowledgement();
            synchronized (lock) {
              context.announcing = null;
              if (!result.isSuccess()
                  || (acknowledgement != null && !acknowledgement.isValidFor(1))) {
                metrics.exportFailed();
              } else if (acknowledgement == null || acknowledgement.rejected() == 0) {
                context.acknowledged = true;
                // A record export that failed meanwhile asks for another announcement
                if (failedRecordExports == context.failuresAtAnnouncement) {
                  context.pending = false;
                }
              } else {
                LOG.debug(
                    "Collector rejected telemetry context {}: {}",
                    context.event,
                    acknowledgement.message());
              }
            }
            announced.succeed();
          });
      return announced;
    }

    @Override
    public CompletableResultCode flush() {
      return delegate.flush();
    }

    @Override
    public CompletableResultCode shutdown() {
      final List<RetainedContext> unacknowledged;
      synchronized (lock) {
        unacknowledged = contexts.values().stream().filter(c -> !c.acknowledged).toList();
        unacknowledged.forEach(context -> context.pending = true);
      }
      final List<CompletableResultCode> pending = new ArrayList<>(deferred);
      unacknowledged.stream().map(this::announce).forEach(pending::add);
      CompletableResultCode.ofAll(pending).join(shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS);
      // Records still waiting are not sent through the exporter being shut down
      stop();
      return delegate.shutdown();
    }
  }

  private static String eventOf(final LogRecordData log) {
    final String event = log.getEventName();
    return event == null ? UNKNOWN_EVENT : event;
  }
}
