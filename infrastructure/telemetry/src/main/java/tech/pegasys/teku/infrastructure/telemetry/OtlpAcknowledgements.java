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
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.export.GrpcResponse;
import io.opentelemetry.sdk.common.export.GrpcSender;
import io.opentelemetry.sdk.common.export.GrpcSenderProvider;
import io.opentelemetry.sdk.common.export.GrpcStatusCode;
import io.opentelemetry.sdk.common.export.HttpResponse;
import io.opentelemetry.sdk.common.export.HttpSender;
import io.opentelemetry.sdk.common.export.HttpSenderProvider;
import io.opentelemetry.sdk.common.export.MessageWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Reads the OTLP {@code ExportLogsServiceResponse} the SDK's exporters receive but discard, so that
 * {@code partial_success} rejections can be counted.
 *
 * <p>The SDK exporters load their gRPC or HTTP sender through a {@link ComponentLoader}. {@link
 * #componentLoader} wraps whichever sender the SDK would have used, decoding each successful
 * response into the {@link Capture} of the export call that sent it. Everything else, including
 * TLS, compression, retries and the request encoding, remains the SDK's.
 */
final class OtlpAcknowledgements {

  private static final ThreadLocal<Capture> CURRENT = new ThreadLocal<>();

  private OtlpAcknowledgements() {}

  /** Runs an SDK export call, capturing the acknowledgement of the request it sends. */
  static CompletableResultCode capture(
      final Capture capture, final Supplier<CompletableResultCode> export) {
    CURRENT.set(capture);
    try {
      return export.get();
    } finally {
      CURRENT.remove();
    }
  }

  /** The capture of the export call running on this thread, if any. */
  static Capture current() {
    return CURRENT.get();
  }

  /** A component loader providing the acknowledgement-reading senders. */
  static ComponentLoader componentLoader(final ClassLoader classLoader) {
    final ComponentLoader delegate = ComponentLoader.forClassLoader(classLoader);
    return new ComponentLoader() {
      @Override
      @SuppressWarnings("unchecked")
      public <T> Iterable<T> load(final Class<T> spiClass) {
        final List<T> components = new ArrayList<>();
        for (final T component : delegate.load(spiClass)) {
          if (component instanceof GrpcSenderProvider provider) {
            components.add((T) wrapGrpc(provider));
          } else if (component instanceof HttpSenderProvider provider) {
            components.add((T) wrapHttp(provider));
          } else {
            components.add(component);
          }
        }
        return components;
      }
    };
  }

  static GrpcSenderProvider wrapGrpc(final GrpcSenderProvider provider) {
    return config -> wrapGrpc(provider.createSender(config));
  }

  static HttpSenderProvider wrapHttp(final HttpSenderProvider provider) {
    return config -> wrapHttp(provider.createSender(config));
  }

  static GrpcSender wrapGrpc(final GrpcSender sender) {
    return new GrpcSender() {
      @Override
      public void send(
          final MessageWriter messageWriter,
          final Consumer<GrpcResponse> onResponse,
          final Consumer<Throwable> onError) {
        final Capture capture = CURRENT.get();
        sender.send(
            messageWriter,
            response -> {
              if (capture != null && response.getStatusCode() == GrpcStatusCode.OK) {
                capture.acknowledgement = Acknowledgement.decode(response.getResponseMessage());
              }
              onResponse.accept(response);
            },
            onError);
      }

      @Override
      public CompletableResultCode shutdown() {
        return sender.shutdown();
      }
    };
  }

  static HttpSender wrapHttp(final HttpSender sender) {
    return new HttpSender() {
      @Override
      public void send(
          final MessageWriter messageWriter,
          final Consumer<HttpResponse> onResponse,
          final Consumer<Throwable> onError) {
        final Capture capture = CURRENT.get();
        sender.send(
            messageWriter,
            response -> {
              if (capture != null && response.getStatusCode() == 200) {
                capture.acknowledgement = Acknowledgement.decode(response.getResponseBody());
              }
              onResponse.accept(response);
            },
            onError);
      }

      @Override
      public CompletableResultCode shutdown() {
        return sender.shutdown();
      }
    };
  }

  /** Where the acknowledgement of one export call is recorded. */
  static final class Capture {
    private volatile Acknowledgement acknowledgement;

    /** The decoded acknowledgement, or null when no successful response was observed. */
    Acknowledgement acknowledgement() {
      return acknowledgement;
    }

    /** Records an acknowledgement; for exporters that report one without a wrapped sender. */
    void acknowledge(final Acknowledgement acknowledgement) {
      this.acknowledgement = acknowledgement;
    }
  }

  /**
   * A decoded {@code ExportLogsServiceResponse}: the {@code partial_success} rejected count and
   * message, both default when unset.
   *
   * @param valid false when the response could not be decoded
   */
  record Acknowledgement(boolean valid, long rejected, String message) {
    static final Acknowledgement FULL = new Acknowledgement(true, 0, "");
    static final Acknowledgement INVALID = new Acknowledgement(false, 0, "");

    // Protobuf tags, (field number << 3) | wire type, of ExportLogsServiceResponse.partial_success
    // and of its ExportLogsPartialSuccess fields rejected_log_records and error_message
    private static final long PARTIAL_SUCCESS_TAG = 10;
    private static final long REJECTED_LOG_RECORDS_TAG = 8;
    private static final long ERROR_MESSAGE_TAG = 18;

    static Acknowledgement rejected(final long rejected, final String message) {
      return new Acknowledgement(true, rejected, message);
    }

    /** Decodes a response; an empty or absent body is a full acknowledgement. */
    static Acknowledgement decode(final byte[] response) {
      if (response == null || response.length == 0) {
        return FULL;
      }
      try {
        final ProtoReader reader = new ProtoReader(response, 0, response.length);
        Acknowledgement result = FULL;
        while (reader.hasMore()) {
          final long tag = reader.varint();
          if (tag == PARTIAL_SUCCESS_TAG) {
            result = decodePartialSuccess(reader.bytes());
          } else {
            reader.skip((int) (tag & 7));
          }
        }
        return result;
      } catch (final IllegalArgumentException | IndexOutOfBoundsException e) {
        return INVALID;
      }
    }

    private static Acknowledgement decodePartialSuccess(final ProtoReader reader) {
      long rejected = 0;
      String message = "";
      while (reader.hasMore()) {
        final long tag = reader.varint();
        if (tag == REJECTED_LOG_RECORDS_TAG) {
          rejected = reader.varint();
        } else if (tag == ERROR_MESSAGE_TAG) {
          message = reader.bytes().string();
        } else {
          reader.skip((int) (tag & 7));
        }
      }
      return rejected(rejected, message);
    }

    /** Whether a valid acknowledgement of {@code submitted} records rejects {@code rejected}. */
    boolean isValidFor(final int submitted) {
      return valid && rejected >= 0 && rejected <= submitted;
    }
  }

  /** The minimal protobuf wire reader the response needs. */
  private static final class ProtoReader {
    private final byte[] buffer;
    private int position;
    private final int limit;

    ProtoReader(final byte[] buffer, final int position, final int limit) {
      this.buffer = buffer;
      this.position = position;
      this.limit = limit;
    }

    boolean hasMore() {
      return position < limit;
    }

    long varint() {
      long result = 0;
      for (int shift = 0; shift < 64; shift += 7) {
        if (position >= limit) {
          throw new IllegalArgumentException("Truncated varint");
        }
        final byte b = buffer[position++];
        result |= (long) (b & 0x7f) << shift;
        if (b >= 0) {
          return result;
        }
      }
      throw new IllegalArgumentException("Malformed varint");
    }

    ProtoReader bytes() {
      final long length = varint();
      if (length < 0 || length > limit - position) {
        throw new IllegalArgumentException("Truncated field");
      }
      final ProtoReader field = new ProtoReader(buffer, position, position + (int) length);
      position += (int) length;
      return field;
    }

    String string() {
      return new String(buffer, position, limit - position, StandardCharsets.UTF_8);
    }

    void skip(final int wireType) {
      switch (wireType) {
        case 0 -> varint();
        case 1 -> advance(8);
        case 2 -> bytes();
        case 5 -> advance(4);
        default -> throw new IllegalArgumentException("Unsupported wire type " + wireType);
      }
    }

    private void advance(final int count) {
      if (count > limit - position) {
        throw new IllegalArgumentException("Truncated field");
      }
      position += count;
    }
  }
}
