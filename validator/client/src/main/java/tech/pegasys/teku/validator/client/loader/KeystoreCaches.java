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

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.io.Files.getNameWithoutExtension;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.xmss.VrfTree;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * The caches a key tool may write next to an ERC-8519 keystore, under the keystore's name: its
 * leanXMSS key in {@code .xmsscache} and its VRF tree in {@code .vrfcache} ({@link
 * Erc8519CacheFormat}). They only load for the keystore's seed and public values, so they needn't
 * be trusted.
 */
class KeystoreCaches {

  private static final Logger LOG = LogManager.getLogger();
  static final String XMSS_CACHE_EXTENSION = ".xmsscache";
  static final String VRF_CACHE_EXTENSION = ".vrfcache";

  private final AtomicBoolean alreadyWarned = new AtomicBoolean();

  /** Empty if the keystore has no such cache, or it can't be used (logged). */
  Optional<XmssSigningKey> loadXmssKey(final PqKeystore keystore, final Bytes32 xmssSeed) {
    return load(
        cacheFile(keystore, XMSS_CACHE_EXTENSION),
        Erc8519CacheFormat.xmss(keystore.ranges().xmssLeaves()),
        cache ->
            Xmss.loadSigningKey(XmssSecretKey.fromBytes(xmssSeed), keystore.publicKey(), cache));
  }

  /** Empty if the keystore has no such cache, or it can't be used (logged). */
  Optional<VrfTree> loadVrfTree(final PqKeystore keystore, final Bytes32 vrfSeed) {
    return load(
        cacheFile(keystore, VRF_CACHE_EXTENSION),
        Erc8519CacheFormat.vrf(keystore.ranges().vrfSlots()),
        cache -> VrfTree.fromCache(vrfSeed, keystore.vrfRoot(), cache));
  }

  private <T> Optional<T> load(
      final Path file,
      final Erc8519CacheFormat format,
      final Function<Bytes, Optional<T>> fromLibraryCache) {
    if (!Files.exists(file)) {
      return Optional.empty();
    }
    try {
      // Before reading it, as it can be a file of any size
      checkArgument(
          Files.size(file) == format.size(),
          "its size is %s bytes, not %s",
          Files.size(file),
          format.size());
      final Optional<T> loaded =
          fromLibraryCache.apply(format.toLibraryCache(Bytes.wrap(Files.readAllBytes(file))));
      checkArgument(loaded.isPresent(), "it is not of the keystore's key");
      return loaded;
    } catch (final IOException | IllegalArgumentException e) {
      // The first is a warning, as a node's keys would otherwise each log the same problem
      LOG.log(
          alreadyWarned.getAndSet(true) ? Level.DEBUG : Level.WARN,
          "Ignoring the key cache {}: {}. Other such caches are logged at debug",
          file,
          e.getMessage());
      return Optional.empty();
    }
  }

  private static Path cacheFile(final PqKeystore keystore, final String extension) {
    final String name = keystore.file().getFileName().toString();
    return keystore.file().resolveSibling(getNameWithoutExtension(name) + extension);
  }
}
