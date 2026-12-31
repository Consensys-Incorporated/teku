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

import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRange;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * A network's pregenerated leanXMSS key caches ({@code --xmss-cache-url}, ethereum-package {@code
 * xmss_cache_url}), which save a node building each key on its first start: over 2^20 leaves that
 * takes about 37 seconds of CPU time a key. The file holds one {@link XmssSigningKey#cacheToBytes()
 * cache} per account of the keys' mnemonic, in account order, all over the same leaves and so of
 * one size (2,568 bytes over 2^20). An ERC-8519 keystore names its account and its leaves, and only
 * that account's record is read.
 *
 * <p>A record only loads for the seed and public key of its key, and the public key is the
 * keystore's, so the file needn't be trusted: a record of another key, range or format is refused
 * and the key is built instead.
 *
 * <p>A URL is read with HTTP range requests of {@value #BLOCK_RECORDS} records each, since a
 * request for one record takes about as long as one for many, and a node's accounts are usually
 * consecutive. Keys loading in parallel share the block their accounts fall in, and a few recent
 * blocks are kept for the keys that follow.
 */
class PublishedXmssCaches {

  private static final Logger LOG = LogManager.getLogger();

  // A bound on the accounts asked of a file, well above any devnet's key set (orb-devnet-0's has
  // 65,536 keys)
  static final long MAX_ACCOUNTS = 1L << 20;
  // 64 records of 2^20 leaves are 164 kB
  static final int BLOCK_RECORDS = 64;
  // Enough for the keys loading in parallel to each have their block, and to spare
  private static final int MAX_CACHED_BLOCKS = 16;
  private static final int CONNECT_TIMEOUT_MILLIS = 5_000;
  private static final int READ_TIMEOUT_MILLIS = 30_000;
  private static final Pattern CONTENT_RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");

  private final URI source;
  private final AtomicBoolean loggedFailure = new AtomicBoolean();
  // Concurrent loads of one block wait for a single request. A failed request isn't kept, so the
  // next key in its block tries again.
  private final LoadingCache<Block, Bytes> httpBlocks =
      CacheBuilder.newBuilder()
          .maximumSize(MAX_CACHED_BLOCKS)
          .softValues()
          .build(
              new CacheLoader<>() {
                @Override
                public Bytes load(final Block block) throws IOException {
                  return readHttpBlock(block);
                }
              });

  PublishedXmssCaches(final URI source) {
    this.source = source;
  }

  URI getSource() {
    return source;
  }

  /**
   * The key of {@code account} loaded from its record, or empty if the record can't be read, isn't
   * of {@code secretKey} and {@code publicKey}, or isn't over {@code leaves} (each logged).
   */
  Optional<XmssSigningKey> load(
      final long account,
      final XmssSecretKey secretKey,
      final XmssPublicKey publicKey,
      final PqKeyRange leaves) {
    final Bytes record;
    try {
      record = readRecord(account, XmssSigningKey.cacheSize(leaves.first(), leaves.last()));
    } catch (final IOException | RuntimeException e) {
      logFailure(
          "Unable to read the pregenerated leanXMSS key cache of account {} (key {}) from {}: {}",
          account,
          publicKey,
          source,
          e.getMessage());
      return Optional.empty();
    }
    final Optional<XmssSigningKey> key = Xmss.loadSigningKey(secretKey, publicKey, record);
    if (key.isEmpty()) {
      logFailure(
          "The pregenerated leanXMSS key cache of account {} from {} is not of key {} over the"
              + " leaves {}",
          account,
          source,
          publicKey,
          leaves);
      return Optional.empty();
    }
    if (!key.get().getFirstLeafIndex().equals(leaves.first())
        || !key.get().getLastLeafIndex().equals(leaves.last())) {
      // The record has our size, so this is a range of as many bottom trees: refuse it
      logFailure(
          "The pregenerated leanXMSS key cache of account {} from {} is over the leaves {}:{}, not"
              + " {}",
          account,
          source,
          key.get().getFirstLeafIndex(),
          key.get().getLastLeafIndex(),
          leaves);
      key.get().close();
      return Optional.empty();
    }
    return key;
  }

  // The first failure is a warning, as it may be the configuration's; the rest are debug, as a
  // node's keys would otherwise each log the same problem
  private void logFailure(final String message, final Object... params) {
    if (!loggedFailure.getAndSet(true)) {
      LOG.warn(
          message + ". Its key is built instead; other keys' failures are logged at debug", params);
    } else {
      LOG.debug(message, params);
    }
  }

  private Bytes readRecord(final long account, final int recordSize) throws IOException {
    if (account < 0 || account >= MAX_ACCOUNTS) {
      throw new IOException("account " + account + " is beyond the " + MAX_ACCOUNTS + " read");
    }
    final String scheme = Optional.ofNullable(source.getScheme()).orElse("file");
    return switch (scheme) {
      case "http", "https" -> readHttpRecord(account, recordSize);
      case "file" ->
          readFileRecord(
              Path.of(source.getScheme() == null ? source.toString() : source.getPath()),
              account * recordSize,
              recordSize);
      default -> throw new IOException("unsupported URL scheme " + scheme);
    };
  }

  private static Bytes readFileRecord(final Path path, final long start, final int recordSize)
      throws IOException {
    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("not a regular file");
    }
    try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
      if (!isValidLength(file.length(), start, recordSize)) {
        throw new IOException(
            "no record of " + recordSize + " bytes at offset " + start + " of " + file.length());
      }
      final byte[] record = new byte[recordSize];
      file.seek(start);
      file.readFully(record);
      return Bytes.wrap(record);
    }
  }

  private Bytes readHttpRecord(final long account, final int recordSize) throws IOException {
    final Bytes block;
    try {
      block = httpBlocks.get(new Block(account / BLOCK_RECORDS, recordSize));
    } catch (final ExecutionException | UncheckedExecutionException e) {
      throw e.getCause() instanceof IOException cause ? cause : new IOException(e.getCause());
    }
    final int offset = Math.toIntExact((account % BLOCK_RECORDS) * recordSize);
    if (block.size() < offset + recordSize) {
      throw new IOException("no record for account " + account);
    }
    // A copy, so the key doesn't keep the whole block
    return block.slice(offset, recordSize).copy();
  }

  private record Block(long index, int recordSize) {}

  /**
   * Reads the records of {@code block}, or as many as the file has: a server answers a range that
   * runs past the end of the file with the part that doesn't.
   */
  private Bytes readHttpBlock(final Block block) throws IOException {
    final int recordSize = block.recordSize();
    final long start = block.index() * BLOCK_RECORDS * recordSize;
    final long requestedEnd =
        Math.min(start + (long) BLOCK_RECORDS * recordSize, MAX_ACCOUNTS * recordSize) - 1;
    final URLConnection connection = source.toURL().openConnection();
    if (!(connection instanceof HttpURLConnection http)) {
      throw new IOException("not an HTTP connection");
    }
    http.setConnectTimeout(CONNECT_TIMEOUT_MILLIS);
    http.setReadTimeout(READ_TIMEOUT_MILLIS);
    http.setRequestProperty("Range", "bytes=" + start + "-" + requestedEnd);
    http.setRequestProperty("Accept-Encoding", "identity");
    try {
      if (http.getResponseCode() != HttpURLConnection.HTTP_PARTIAL) {
        throw new IOException("range request returned HTTP " + http.getResponseCode());
      }
      final Matcher range =
          CONTENT_RANGE.matcher(
              Optional.ofNullable(http.getHeaderField("Content-Range")).orElse(""));
      if (!range.matches()) {
        throw new IOException("unexpected Content-Range");
      }
      final long length = Long.parseLong(range.group(3));
      final long end = Long.parseLong(range.group(2));
      if (Long.parseLong(range.group(1)) != start
          || !isValidLength(length, start, recordSize)
          || end != Math.min(requestedEnd, length - 1)) {
        throw new IOException(
            "unexpected Content-Range "
                + range.group()
                + " for records of "
                + recordSize
                + " bytes; are the keystores' keys over the leaves of the file's?");
      }
      final int size = Math.toIntExact(end - start + 1);
      try (InputStream in = http.getInputStream()) {
        final byte[] records = in.readNBytes(size);
        if (records.length != size) {
          throw new IOException("truncated response");
        }
        return Bytes.wrap(records);
      }
    } finally {
      http.disconnect();
    }
  }

  // A file of whole records, with one at start
  private static boolean isValidLength(final long length, final long start, final int recordSize) {
    return length >= start + recordSize && length % recordSize == 0;
  }
}
