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
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.telemetry.OtlpAcknowledgements.Acknowledgement;
import tech.pegasys.teku.infrastructure.telemetry.OtlpAcknowledgements.Capture;

class OtlpAcknowledgementsTest {

  // partial_success { rejected_log_records: 1, error_message: "x" }
  private static final byte[] REJECTED_ONE = bytes("0a050801120178");

  @Test
  void shouldDecodeFullAcknowledgement() {
    assertThat(Acknowledgement.decode(null)).isEqualTo(Acknowledgement.FULL);
    assertThat(Acknowledgement.decode(new byte[0])).isEqualTo(Acknowledgement.FULL);
    // A partial_success with default fields
    assertThat(Acknowledgement.decode(bytes("0a00"))).isEqualTo(Acknowledgement.FULL);
  }

  @Test
  void shouldDecodePartialSuccess() {
    assertThat(Acknowledgement.decode(REJECTED_ONE)).isEqualTo(Acknowledgement.rejected(1, "x"));
    // A warning: nothing rejected, with a message
    assertThat(Acknowledgement.decode(bytes("0a03120178")))
        .isEqualTo(Acknowledgement.rejected(0, "x"));
    // Unknown fields of each wire type are skipped
    assertThat(
            Acknowledgement.decode(
                bytes("1005" + "190102030405060708" + "2500000000" + "0a0408022801")))
        .isEqualTo(Acknowledgement.rejected(2, ""));
  }

  @Test
  void shouldRejectMalformedResponses() {
    assertThat(Acknowledgement.decode(bytes("0a0508"))).isEqualTo(Acknowledgement.INVALID);
    assertThat(Acknowledgement.decode(bytes("0a"))).isEqualTo(Acknowledgement.INVALID);
    assertThat(Acknowledgement.decode(bytes("0b"))).isEqualTo(Acknowledgement.INVALID);
    assertThat(Acknowledgement.decode(bytes("ffffffffffffffffffffff")))
        .isEqualTo(Acknowledgement.INVALID);
    assertThat(Acknowledgement.INVALID.isValidFor(1)).isFalse();
  }

  @Test
  void shouldValidateRejectedCountAgainstSubmittedRecords() {
    final Acknowledgement negative = Acknowledgement.decode(bytes("0a0b08ffffffffffffffffff01"));
    assertThat(negative.rejected()).isEqualTo(-1);
    assertThat(negative.isValidFor(5)).isFalse();
    assertThat(Acknowledgement.rejected(5, "").isValidFor(5)).isTrue();
    assertThat(Acknowledgement.rejected(6, "").isValidFor(5)).isFalse();
    assertThat(Acknowledgement.FULL.isValidFor(0)).isTrue();
  }

  @Test
  void shouldCaptureGrpcAcknowledgementOfTheCallingExport() {
    final AtomicReference<GrpcResponse> response =
        new AtomicReference<>(grpcResponse(GrpcStatusCode.OK, REJECTED_ONE));
    final GrpcSender sender =
        OtlpAcknowledgements.wrapGrpc(
            new GrpcSender() {
              @Override
              public void send(
                  final MessageWriter writer,
                  final Consumer<GrpcResponse> onResponse,
                  final Consumer<Throwable> onError) {
                onResponse.accept(response.get());
              }

              @Override
              public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
              }
            });

    final Capture capture = new Capture();
    final AtomicReference<GrpcResponse> delivered = new AtomicReference<>();
    OtlpAcknowledgements.capture(
        capture,
        () -> {
          sender.send(null, delivered::set, error -> {});
          return CompletableResultCode.ofSuccess();
        });
    assertThat(capture.acknowledgement()).isEqualTo(Acknowledgement.rejected(1, "x"));
    assertThat(delivered.get()).isSameAs(response.get());

    response.set(grpcResponse(GrpcStatusCode.UNAVAILABLE, new byte[0]));
    final Capture failed = new Capture();
    OtlpAcknowledgements.capture(
        failed,
        () -> {
          sender.send(null, delivered::set, error -> {});
          return CompletableResultCode.ofSuccess();
        });
    assertThat(failed.acknowledgement()).isNull();

    // Sends outside an export call are passed through
    sender.send(null, delivered::set, error -> {});
    assertThat(OtlpAcknowledgements.current()).isNull();
  }

  @Test
  void shouldCaptureHttpAcknowledgementOnlyForOk() {
    final AtomicReference<HttpResponse> response =
        new AtomicReference<>(httpResponse(200, REJECTED_ONE));
    final HttpSender sender =
        OtlpAcknowledgements.wrapHttp(
            new HttpSender() {
              @Override
              public void send(
                  final MessageWriter writer,
                  final Consumer<HttpResponse> onResponse,
                  final Consumer<Throwable> onError) {
                onResponse.accept(response.get());
              }

              @Override
              public CompletableResultCode shutdown() {
                return CompletableResultCode.ofSuccess();
              }
            });

    final Capture capture = new Capture();
    OtlpAcknowledgements.capture(
        capture,
        () -> {
          sender.send(null, r -> {}, error -> {});
          return CompletableResultCode.ofSuccess();
        });
    assertThat(capture.acknowledgement()).isEqualTo(Acknowledgement.rejected(1, "x"));

    response.set(httpResponse(400, REJECTED_ONE));
    final Capture failed = new Capture();
    OtlpAcknowledgements.capture(
        failed,
        () -> {
          sender.send(null, r -> {}, error -> {});
          return CompletableResultCode.ofSuccess();
        });
    assertThat(failed.acknowledgement()).isNull();
  }

  @Test
  void shouldWrapTheSdkSenderProviders() {
    final ComponentLoader loader =
        OtlpAcknowledgements.componentLoader(getClass().getClassLoader());
    final List<GrpcSenderProvider> grpc = list(loader.load(GrpcSenderProvider.class));
    final List<HttpSenderProvider> http = list(loader.load(HttpSenderProvider.class));
    assertThat(grpc).hasSize(1);
    assertThat(http).hasSize(1);
    assertThat(grpc.getFirst().getClass().getName()).doesNotContain("OkHttp");
    assertThat(http.getFirst().getClass().getName()).doesNotContain("OkHttp");
  }

  private static <T> List<T> list(final Iterable<T> iterable) {
    final List<T> result = new ArrayList<>();
    iterable.forEach(result::add);
    return result;
  }

  private static byte[] bytes(final String hex) {
    return HexFormat.of().parseHex(hex);
  }

  private static GrpcResponse grpcResponse(final GrpcStatusCode status, final byte[] message) {
    return new GrpcResponse() {
      @Override
      public GrpcStatusCode getStatusCode() {
        return status;
      }

      @Override
      public String getStatusDescription() {
        return null;
      }

      @Override
      public byte[] getResponseMessage() {
        return message;
      }
    };
  }

  private static HttpResponse httpResponse(final int status, final byte[] body) {
    return new HttpResponse() {
      @Override
      public int getStatusCode() {
        return status;
      }

      @Override
      public String getStatusMessage() {
        return "";
      }

      @Override
      public byte[] getResponseBody() {
        return body;
      }
    };
  }
}
