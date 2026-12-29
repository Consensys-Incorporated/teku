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

import com.google.common.annotations.VisibleForTesting;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.signatures.SlashingProtector;
import tech.pegasys.teku.spec.signatures.xmss.LocalXmssSigner;
import tech.pegasys.teku.spec.signatures.xmss.PqDerivedKeys;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;
import tech.pegasys.teku.spec.signatures.xmss.SlashingProtectedXmssSigner;
import tech.pegasys.teku.spec.signatures.xmss.XmssLeafCounters;
import tech.pegasys.teku.validator.client.PqValidatorKeys;
import tech.pegasys.teku.xmss.Vrf;
import tech.pegasys.teku.xmss.VrfTree;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * Builds a validator's PQ keys from its seeds over the network's ranges ({@code --xmss-leaves},
 * {@code --vrf-slots}). The XMSS key's tree is saved in {@code <cache directory>/<BLS public
 * key>.xmss-cache}, its public key then the tree, and loaded from there on later starts unless it
 * is over other leaves. On a first start, a key from an ERC-8519 keystore loads from the network's
 * published caches ({@code --xmss-cache-url}) if given, and is built otherwise. The VRF tree, which
 * takes about a quarter of a second to derive over 2^20 slots, is saved likewise in {@code <cache
 * directory>/<BLS public key>.vrf-cache}: its first and last slots, each a little-endian uint64,
 * its root, then the tree.
 *
 * <p>Blocks and attestations pass the validator's slashing protection before the XMSS key signs
 * them, and every signature takes its leaf from the key's counter.
 */
public class PqKeyFactory {
  private static final Logger LOG = LogManager.getLogger();
  static final String XMSS_CACHE_SUFFIX = ".xmss-cache";
  static final String VRF_CACHE_SUFFIX = ".vrf-cache";
  private static final int VRF_CACHE_HEADER_SIZE = 2 * Long.BYTES + Vrf.NODE_SIZE;

  private final Spec spec;
  private final SlashingProtector slashingProtector;
  private final XmssLeafCounters leafCounters;
  private final Path cacheDirectory;
  private final SyncDataAccessor cacheAccessor;
  private final AsyncRunner asyncRunner;
  private final PqKeyRanges ranges;
  private final Optional<PublishedXmssCaches> publishedCaches;
  private final BiFunction<Bytes32, PqKeyRanges, XmssSigningKey> xmssKeyBuilder;
  private final Lock buildLock = new ReentrantLock();
  private final AtomicBoolean alreadyWarnedOnMissingAccount = new AtomicBoolean();
  private final AtomicInteger locallyCachedKeyCount = new AtomicInteger();
  private final AtomicInteger publishedKeyCount = new AtomicInteger();
  private final AtomicInteger builtKeyCount = new AtomicInteger();
  private final Set<XmssPublicKey> keysWithoutLeafCounter = ConcurrentHashMap.newKeySet();

  public PqKeyFactory(
      final Spec spec,
      final SlashingProtector slashingProtector,
      final XmssLeafCounters leafCounters,
      final Path cacheDirectory,
      final AsyncRunner asyncRunner,
      final PqKeyRanges ranges) {
    this(
        spec,
        slashingProtector,
        leafCounters,
        cacheDirectory,
        asyncRunner,
        ranges,
        Optional.empty());
  }

  /**
   * @param xmssCacheUrl the network's published key caches ({@code --xmss-cache-url}), if any
   */
  public PqKeyFactory(
      final Spec spec,
      final SlashingProtector slashingProtector,
      final XmssLeafCounters leafCounters,
      final Path cacheDirectory,
      final AsyncRunner asyncRunner,
      final PqKeyRanges ranges,
      final Optional<URI> xmssCacheUrl) {
    this(
        spec,
        slashingProtector,
        leafCounters,
        cacheDirectory,
        asyncRunner,
        xmssCacheUrl.map(url -> new PublishedXmssCaches(url, ranges)),
        ranges,
        PqDerivedKeys::buildXmssKey);
  }

  @VisibleForTesting
  PqKeyFactory(
      final Spec spec,
      final SlashingProtector slashingProtector,
      final XmssLeafCounters leafCounters,
      final Path cacheDirectory,
      final AsyncRunner asyncRunner,
      final Optional<PublishedXmssCaches> publishedCaches,
      final PqKeyRanges ranges,
      final BiFunction<Bytes32, PqKeyRanges, XmssSigningKey> xmssKeyBuilder) {
    this.spec = spec;
    this.slashingProtector = slashingProtector;
    this.leafCounters = leafCounters;
    this.cacheDirectory = cacheDirectory;
    this.cacheAccessor = SyncDataAccessor.create(cacheDirectory);
    this.asyncRunner = asyncRunner;
    this.ranges = ranges;
    this.publishedCaches = publishedCaches;
    this.xmssKeyBuilder = xmssKeyBuilder;
    publishedCaches.ifPresent(
        caches ->
            LOG.info(
                "Loading the leanXMSS keys of ERC-8519 keystores from {}, with records of {} bytes"
                    + " for the leaves {}",
                caches.getSource(),
                XmssSigningKey.cacheSize(ranges.xmssLeaves().first(), ranges.xmssLeaves().last()),
                ranges.xmssLeaves()));
  }

  public PqKeyRanges getRanges() {
    return ranges;
  }

  /**
   * Logs where the leanXMSS keys loaded so far came from, and how many have no leaf counter. A
   * built key takes far longer than a cached one, so this shows whether the caches are used.
   */
  public void logXmssKeySummary() {
    LOG.info(
        "leanXMSS keys loaded so far: {} from the local cache, {} from the published caches, {}"
            + " built from their seeds",
        locallyCachedKeyCount,
        publishedKeyCount,
        builtKeyCount);
    if (!keysWithoutLeafCounter.isEmpty()) {
      LOG.info(
          "{} of these leanXMSS keys have no leaf counter, so they are new or have lost it. They"
              + " start past every leaf they can have used by now",
          keysWithoutLeafCounter.size());
    }
  }

  public PqValidatorKeys create(final BLSPublicKey blsPublicKey, final PqValidatorSeeds seeds) {
    return create(blsPublicKey, seeds, Optional.empty());
  }

  /**
   * @param publishedKey the account and XMSS public key an ERC-8519 keystore names, to load the key
   *     from the network's published caches when it isn't cached locally
   */
  public PqValidatorKeys create(
      final BLSPublicKey blsPublicKey,
      final PqValidatorSeeds seeds,
      final Optional<PublishedKey> publishedKey) {
    final XmssSigningKey xmssKey = loadXmssKey(blsPublicKey, seeds.xmssSeed(), publishedKey);
    openLeafCounter(xmssKey.getPublicKey());
    return new PqValidatorKeys(
        new SlashingProtectedXmssSigner(
            blsPublicKey,
            slashingProtector,
            new LocalXmssSigner(spec, xmssKey, leafCounters, asyncRunner)),
        loadVrfTree(blsPublicKey, seeds.vrfSeed()));
  }

  // The validator still loads if this fails: it can't sign, but the node's others can
  private void openLeafCounter(final XmssPublicKey publicKey) {
    try {
      if (!leafCounters.openCounter(publicKey)) {
        keysWithoutLeafCounter.add(publicKey);
      }
    } catch (final IOException | IllegalArgumentException e) {
      LOG.error(
          "Unable to read the leaf counter of XMSS key {}, which will sign nothing", publicKey, e);
    }
  }

  /** A key's account of the keys' mnemonic, and its public key, as its keystore names them. */
  public record PublishedKey(long account, XmssPublicKey publicKey) {}

  private XmssSigningKey loadXmssKey(
      final BLSPublicKey blsPublicKey,
      final Bytes32 xmssSeed,
      final Optional<PublishedKey> publishedKey) {
    final Path cachePath =
        cacheDirectory.resolve(
            blsPublicKey.toBytesCompressed().toUnprefixedHexString() + XMSS_CACHE_SUFFIX);
    final Optional<XmssSigningKey> cached = readCachedKey(cachePath, xmssSeed);
    if (cached.isPresent()) {
      locallyCachedKeyCount.incrementAndGet();
      return cached.get();
    }
    final Optional<XmssSigningKey> published =
        publishedCaches.flatMap(
            caches -> loadPublishedKey(caches, blsPublicKey, xmssSeed, publishedKey));
    final XmssSigningKey key = published.orElseGet(() -> buildXmssKey(xmssSeed));
    (published.isPresent() ? publishedKeyCount : builtKeyCount).incrementAndGet();
    try {
      cacheAccessor.syncedWrite(
          cachePath, Bytes.concatenate(key.getPublicKey().toBytes(), key.cacheToBytes()));
    } catch (final IOException e) {
      LOG.warn("Unable to save the XMSS key cache {}: {}", cachePath, e.getMessage());
    }
    return key;
  }

  // Keys load on several threads, but each build uses every core: several at once would finish no
  // sooner and leave less CPU to the duties of the validators that have already loaded
  private XmssSigningKey buildXmssKey(final Bytes32 xmssSeed) {
    buildLock.lock();
    try {
      return xmssKeyBuilder.apply(xmssSeed, ranges);
    } finally {
      buildLock.unlock();
    }
  }

  // Empty, so the key is built, if the published caches don't have it
  private Optional<XmssSigningKey> loadPublishedKey(
      final PublishedXmssCaches caches,
      final BLSPublicKey blsPublicKey,
      final Bytes32 xmssSeed,
      final Optional<PublishedKey> publishedKey) {
    if (publishedKey.isEmpty()) {
      // The first is a warning, as a node's keys would otherwise each log the same
      LOG.log(
          alreadyWarnedOnMissingAccount.getAndSet(true) ? Level.DEBUG : Level.WARN,
          "Validator {} has no keystore account to find its leanXMSS key by in {}. Its key is built"
              + " instead, which is much slower; other such keys are logged at debug",
          blsPublicKey,
          caches.getSource());
      return Optional.empty();
    }
    return caches.load(
        publishedKey.get().account(),
        XmssSecretKey.fromBytes(xmssSeed),
        publishedKey.get().publicKey());
  }

  private VrfTree loadVrfTree(final BLSPublicKey blsPublicKey, final Bytes32 vrfSeed) {
    final Path cachePath =
        cacheDirectory.resolve(
            blsPublicKey.toBytesCompressed().toUnprefixedHexString() + VRF_CACHE_SUFFIX);
    final Optional<VrfTree> cached = readCachedVrfTree(cachePath, vrfSeed);
    if (cached.isPresent()) {
      return cached.get();
    }
    final VrfTree tree = PqDerivedKeys.deriveVrfTree(vrfSeed, ranges);
    try {
      cacheAccessor.syncedWrite(
          cachePath, Bytes.concatenate(vrfSlotsHeader(), tree.getRoot(), tree.cacheToBytes()));
    } catch (final IOException e) {
      LOG.warn("Unable to save the VRF tree cache {}: {}", cachePath, e.getMessage());
    }
    return tree;
  }

  // Empty, so the tree is derived again, unless the cache is of this seed and the network's slots
  private Optional<VrfTree> readCachedVrfTree(final Path cachePath, final Bytes32 vrfSeed) {
    final Optional<Bytes> cache;
    try {
      cache = cacheAccessor.read(cachePath);
    } catch (final IOException e) {
      LOG.warn("Unable to read the VRF tree cache {}: {}", cachePath, e.getMessage());
      return Optional.empty();
    }
    return cache
        .filter(bytes -> bytes.size() > VRF_CACHE_HEADER_SIZE)
        // The cache starts with the slots its tree is over
        .filter(bytes -> bytes.slice(0, 2 * Long.BYTES).equals(vrfSlotsHeader()))
        .flatMap(
            bytes ->
                VrfTree.fromCache(
                    vrfSeed,
                    bytes.slice(2 * Long.BYTES, Vrf.NODE_SIZE),
                    bytes.slice(VRF_CACHE_HEADER_SIZE)));
  }

  private Bytes vrfSlotsHeader() {
    return Bytes.concatenate(
        Bytes.ofUnsignedLong(ranges.vrfSlots().first().longValue(), ByteOrder.LITTLE_ENDIAN),
        Bytes.ofUnsignedLong(ranges.vrfSlots().last().longValue(), ByteOrder.LITTLE_ENDIAN));
  }

  // Empty, so the key is built again, unless the cache is of this seed and the network's leaves
  private Optional<XmssSigningKey> readCachedKey(final Path cachePath, final Bytes32 xmssSeed) {
    final Optional<Bytes> cache;
    try {
      cache = cacheAccessor.read(cachePath);
    } catch (final IOException e) {
      LOG.warn("Unable to read the XMSS key cache {}: {}", cachePath, e.getMessage());
      return Optional.empty();
    }
    return cache
        .filter(bytes -> bytes.size() > XmssConstants.PUBLIC_KEY_SIZE)
        .flatMap(
            bytes ->
                Xmss.loadSigningKey(
                    XmssSecretKey.fromBytes(xmssSeed),
                    XmssPublicKey.fromBytes(bytes.slice(0, XmssConstants.PUBLIC_KEY_SIZE)),
                    bytes.slice(XmssConstants.PUBLIC_KEY_SIZE)))
        .flatMap(
            key -> {
              if (PqDerivedKeys.isOverXmssLeaves(key, ranges)) {
                return Optional.of(key);
              }
              key.close();
              return Optional.empty();
            });
  }
}
