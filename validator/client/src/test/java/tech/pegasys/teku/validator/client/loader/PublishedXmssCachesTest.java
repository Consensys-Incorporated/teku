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

package tech.pegasys.teku.validator.client.loader;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRange;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSigningKey;

/** A network's published key caches: one record per account, all over the same leaves. */
class PublishedXmssCachesTest {

  // Few leaves, so a key is quick to build
  private static final PqKeyRange LEAVES = PqKeyRange.of(0, 2047);
  // The ERC-8519 header, then the root of the only bottom tree
  private static final int RECORD_SIZE = 30;
  private static final Bytes VERSION_AND_LEVEL = Bytes.of(1, 13);
  // Enough accounts for two blocks of records
  private static final int ACCOUNTS = PublishedXmssCaches.BLOCK_RECORDS + 3;

  private static final List<XmssSecretKey> SECRET_KEYS = new ArrayList<>();
  private static final List<XmssPublicKey> PUBLIC_KEYS = new ArrayList<>();
  private static Bytes records;

  @TempDir Path tempDir;
  private HttpServer server;
  private final AtomicInteger requests = new AtomicInteger();

  @BeforeAll
  static void publishKeys() {
    final List<Bytes> caches = new ArrayList<>();
    for (int account = 0; account < ACCOUNTS; account++) {
      final XmssSecretKey secretKey =
          XmssSecretKey.fromBytes(Bytes32.leftPad(Bytes.ofUnsignedInt(account + 1)));
      try (XmssSigningKey key = Xmss.loadSigningKey(secretKey, LEAVES.first(), LEAVES.last())) {
        SECRET_KEYS.add(secretKey);
        PUBLIC_KEYS.add(key.getPublicKey());
        caches.add(Bytes.concatenate(VERSION_AND_LEVEL, key.cacheToBytes()));
      }
    }
    records = Bytes.concatenate(caches);
  }

  @AfterAll
  static void clear() {
    SECRET_KEYS.clear();
    PUBLIC_KEYS.clear();
  }

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void recordsAreTheSizeOfACacheOverTheirLeaves() {
    assertThat(records.size()).isEqualTo(ACCOUNTS * RECORD_SIZE);
  }

  @Test
  void loadsEachAccountsKeyFromAFile() throws IOException {
    final PublishedXmssCaches caches = new PublishedXmssCaches(file(records).toUri());

    for (final int account : List.of(0, 1, ACCOUNTS - 1)) {
      assertLoads(caches, account);
    }
  }

  @Test
  void readsAPathWithoutAScheme() throws IOException {
    final URI path = URI.create(file(records).toString());
    assertThat(path.getScheme()).isNull();

    assertLoads(new PublishedXmssCaches(path), 2);
  }

  @Test
  void refusesTheRecordOfAnotherAccount() throws IOException {
    final PublishedXmssCaches caches = new PublishedXmssCaches(file(records).toUri());

    assertThat(caches.load(3, SECRET_KEYS.get(4), PUBLIC_KEYS.get(4), LEAVES)).isEmpty();
  }

  @Test
  void refusesARecordForAnotherPublicKey() throws IOException {
    final PublishedXmssCaches caches = new PublishedXmssCaches(file(records).toUri());

    assertThat(caches.load(3, SECRET_KEYS.get(3), PUBLIC_KEYS.get(4), LEAVES)).isEmpty();
  }

  @Test
  void refusesAccountsBeyondTheFile() throws IOException {
    final PublishedXmssCaches caches = new PublishedXmssCaches(file(records).toUri());

    assertThat(caches.load(ACCOUNTS, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES)).isEmpty();
    assertThat(caches.load(-1, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES)).isEmpty();
    assertThat(
            caches.load(
                PublishedXmssCaches.MAX_ACCOUNTS, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES))
        .isEmpty();
  }

  @Test
  void refusesAFileThatIsNotWholeRecords() throws IOException {
    final PublishedXmssCaches caches =
        new PublishedXmssCaches(file(records.slice(0, 4 * RECORD_SIZE + 1)).toUri());

    assertThat(caches.load(0, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES)).isEmpty();
  }

  @Test
  void refusesAMissingFile() {
    final PublishedXmssCaches caches =
        new PublishedXmssCaches(tempDir.resolve("missing.xmss").toUri());

    assertThat(caches.load(0, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES)).isEmpty();
  }

  @Test
  void refusesARecordOverOtherLeaves() throws IOException {
    // One bottom tree, as the keystore's leaves have, so the record has their size
    final PqKeyRange keystoreLeaves = PqKeyRange.of(0, 1023);
    final PqKeyRange otherLeaves = PqKeyRange.of(0, 511);
    assertThat(Erc8519CacheFormat.xmss(otherLeaves).size())
        .isEqualTo(Erc8519CacheFormat.xmss(keystoreLeaves).size());
    final Bytes otherRecord;
    final XmssPublicKey otherPublicKey;
    try (XmssSigningKey key =
        Xmss.loadSigningKey(SECRET_KEYS.get(0), otherLeaves.first(), otherLeaves.last())) {
      otherRecord = Bytes.concatenate(VERSION_AND_LEVEL, key.cacheToBytes());
      otherPublicKey = key.getPublicKey();
    }
    final PublishedXmssCaches caches = new PublishedXmssCaches(file(otherRecord).toUri());

    assertThat(caches.load(0, SECRET_KEYS.get(0), otherPublicKey, keystoreLeaves)).isEmpty();
  }

  @Test
  void refusesRecordsWithoutTheErc8519Header() throws IOException {
    // The library's caches, as orb-devnet-1 published them
    final Bytes oldRecords =
        Bytes.concatenate(
            IntStream.range(0, ACCOUNTS)
                .mapToObj(account -> records.slice(account * RECORD_SIZE + 2, RECORD_SIZE - 2))
                .toArray(Bytes[]::new));
    final PublishedXmssCaches caches = new PublishedXmssCaches(file(oldRecords).toUri());

    for (int account = 0; account < 2; account++) {
      assertThat(caches.load(account, SECRET_KEYS.get(account), PUBLIC_KEYS.get(account), LEAVES))
          .isEmpty();
    }
  }

  @Test
  void refusesAnUnsupportedScheme() {
    final PublishedXmssCaches caches =
        new PublishedXmssCaches(URI.create("ftp://localhost/keys.xmss"));

    assertThat(caches.load(0, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES)).isEmpty();
  }

  @Test
  void loadsKeysOverHttpWithARequestPerBlockOfRecords() throws IOException {
    final PublishedXmssCaches caches = new PublishedXmssCaches(serve(this::serveRange));

    for (int account = 0; account < 5; account++) {
      assertLoads(caches, account);
    }
    assertThat(requests).hasValue(1);

    // The last block is short: the server sends the records the file has
    assertLoads(caches, ACCOUNTS - 1);
    assertThat(requests).hasValue(2);
    assertThat(caches.load(ACCOUNTS, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES)).isEmpty();
  }

  @Test
  void retriesABlockWhoseRequestFailed() throws IOException {
    final AtomicInteger failuresLeft = new AtomicInteger(1);
    final PublishedXmssCaches caches =
        new PublishedXmssCaches(
            serve(
                exchange -> {
                  if (failuresLeft.getAndDecrement() > 0) {
                    reply(exchange, 503, Bytes.EMPTY, Optional.empty());
                  } else {
                    serveRange(exchange);
                  }
                }));

    assertThat(caches.load(0, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES)).isEmpty();
    assertLoads(caches, 1);
  }

  @Test
  void refusesAServerThatIgnoresTheRange() throws IOException {
    final PublishedXmssCaches caches =
        new PublishedXmssCaches(serve(exchange -> reply(exchange, 200, records, Optional.empty())));

    assertThat(caches.load(0, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES)).isEmpty();
  }

  @Test
  void refusesAFileOfOtherRecordsOverHttp() throws IOException {
    // Records of another size don't fill the file to a whole number of ours
    final Bytes otherRecords = records.slice(0, records.size() - 1);
    final PublishedXmssCaches caches =
        new PublishedXmssCaches(serve(exchange -> serveRange(exchange, otherRecords)));

    assertThat(caches.load(0, SECRET_KEYS.get(0), PUBLIC_KEYS.get(0), LEAVES)).isEmpty();
  }

  private void assertLoads(final PublishedXmssCaches caches, final int account) {
    final Optional<XmssSigningKey> key =
        caches.load(account, SECRET_KEYS.get(account), PUBLIC_KEYS.get(account), LEAVES);
    assertThat(key).isPresent();
    try (XmssSigningKey loaded = key.get()) {
      assertThat(loaded.getPublicKey()).isEqualTo(PUBLIC_KEYS.get(account));
      assertThat(loaded.getFirstLeafIndex()).isEqualTo(LEAVES.first());
      assertThat(loaded.getLastLeafIndex()).isEqualTo(LEAVES.last());
      final Bytes message = Bytes.repeat((byte) account, 40);
      assertThat(Xmss.verify(PUBLIC_KEYS.get(account), message, loaded.sign(UInt64.ONE, message)))
          .isTrue();
    }
  }

  private Path file(final Bytes content) throws IOException {
    final Path file = tempDir.resolve("keys.xmss");
    Files.write(file, content.toArrayUnsafe());
    return file;
  }

  private interface Handler {
    void handle(HttpExchange exchange) throws IOException;
  }

  private URI serve(final Handler handler) throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/",
        exchange -> {
          requests.incrementAndGet();
          try (exchange) {
            handler.handle(exchange);
          }
        });
    server.start();
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/keys.xmss");
  }

  private void serveRange(final HttpExchange exchange) throws IOException {
    serveRange(exchange, records);
  }

  private static final Pattern RANGE = Pattern.compile("bytes=(\\d+)-(\\d+)");

  private static void serveRange(final HttpExchange exchange, final Bytes file) throws IOException {
    final Matcher range =
        RANGE.matcher(
            Optional.ofNullable(exchange.getRequestHeaders().getFirst("Range")).orElse(""));
    if (!range.matches()) {
      reply(exchange, 200, file, Optional.empty());
      return;
    }
    final long start = Long.parseLong(range.group(1));
    if (start >= file.size()) {
      reply(exchange, 416, Bytes.EMPTY, Optional.of("bytes */" + file.size()));
      return;
    }
    final long end = Math.min(Long.parseLong(range.group(2)), file.size() - 1);
    reply(
        exchange,
        206,
        file.slice((int) start, (int) (end - start + 1)),
        Optional.of("bytes " + start + "-" + end + "/" + file.size()));
  }

  private static void reply(
      final HttpExchange exchange,
      final int status,
      final Bytes body,
      final Optional<String> contentRange)
      throws IOException {
    contentRange.ifPresent(value -> exchange.getResponseHeaders().add("Content-Range", value));
    exchange.sendResponseHeaders(status, body.isEmpty() ? -1 : body.size());
    if (!body.isEmpty()) {
      try (OutputStream out = exchange.getResponseBody()) {
        out.write(body.toArrayUnsafe());
      }
    }
  }
}
