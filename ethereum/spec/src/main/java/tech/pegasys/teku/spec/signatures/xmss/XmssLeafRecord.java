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

package tech.pegasys.teku.spec.signatures.xmss;

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_PROPOSER_PREFERENCES;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_ATTESTATION_LEAVES;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_BUILDER_BID_LEAVES;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_LEAVES_PER_SLOT;
import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_RESERVED_LEAVES;

import com.google.common.base.MoreObjects;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.xmss.XmssConstants;

/**
 * The leaves one leanXMSS key has signed at, and the signing root at each (PQ validator.md,
 * "Protection best practices"). A key must never sign two different messages at the same leaf: that
 * exposes the leaf and lets anyone forge signatures at it.
 *
 * <p>The record splits the leaves into the spec's regions:
 *
 * <ul>
 *   <li>Reserved leaves, for messages without a slot (preregistration, voluntary exits). Every
 *       signed reserved leaf is kept, and new ones are allocated in increasing order, each once.
 *   <li>Attestation leaves (one per target epoch), builder bid leaves and per-slot leaves. Each of
 *       these keeps the exact signing roots of its most recent leaves, within a window, and a
 *       watermark below which it refuses every leaf. Leaves are signed in roughly increasing order
 *       within a region, so refusing an old leaf costs at most a re-broadcast, and the record stays
 *       small enough to rewrite in full for each signature.
 * </ul>
 *
 * <p>A record started after genesis may be missing leaves its key signed with an earlier record,
 * for example after the slashing protection directory was deleted. It therefore starts with {@link
 * StartLimits}, which refuse every message the key could have signed before then.
 *
 * <p>The record is the same on every network: two networks' messages differ in their signing roots,
 * so one key used on both still must not reuse a leaf.
 */
public final class XmssLeafRecord {

  private static final byte VERSION = 2;
  // Version 1 records have no start limits
  private static final byte VERSION_WITHOUT_START_LIMITS = 1;

  /**
   * What a record started at {@code slot} refuses to sign, because a previous record of the key
   * could have signed it: attestations for target epochs before {@code firstAttestationEpoch},
   * proposer preferences for proposal slots before {@code firstPreferencesSlot}, which are signed
   * up to an epoch ahead, and every other per-slot message for slots up to {@code slot}. Reserved
   * leaves have no limit: nothing says which ones were used.
   */
  public record StartLimits(
      UInt64 slot, UInt64 firstAttestationEpoch, UInt64 firstPreferencesSlot) {}

  /** The leaf regions, in leaf order. */
  enum Region {
    RESERVED(UInt64.ZERO, XMSS_RESERVED_LEAVES, Optional.empty()),
    // One leaf per target epoch; attesting more than 64 epochs back is never needed
    ATTESTATION(XMSS_RESERVED_LEAVES, XMSS_ATTESTATION_LEAVES, Optional.of(64L)),
    BUILDER_BID(
        XMSS_RESERVED_LEAVES.plus(XMSS_ATTESTATION_LEAVES),
        XMSS_BUILDER_BID_LEAVES,
        Optional.of(1L << 14)),
    // Proposer preferences are signed up to an epoch ahead of the other per-slot messages, so the
    // window spans 2,048 slots
    PER_SLOT(
        XMSS_RESERVED_LEAVES.plus(XMSS_ATTESTATION_LEAVES).plus(XMSS_BUILDER_BID_LEAVES),
        XmssConstants.MAX_LEAF_INDEX
            .plus(1)
            .minus(
                XMSS_RESERVED_LEAVES.plus(XMSS_ATTESTATION_LEAVES).plus(XMSS_BUILDER_BID_LEAVES)),
        Optional.of(1L << 14));

    private final UInt64 start;
    private final UInt64 size;
    private final Optional<Long> window;

    Region(final UInt64 start, final UInt64 size, final Optional<Long> window) {
      this.start = start;
      this.size = size;
      this.window = window;
    }

    boolean contains(final UInt64 leaf) {
      return leaf.isGreaterThanOrEqualTo(start) && leaf.isLessThan(start.plus(size));
    }

    static Region of(final UInt64 leaf) {
      for (final Region region : values()) {
        if (region.contains(leaf)) {
          return region;
        }
      }
      throw new IllegalArgumentException("Leaf " + leaf + " is beyond the key's leaves");
    }
  }

  /** The signed leaves of one region and the lowest leaf it may still sign. */
  private record RegionRecord(UInt64 watermark, NavigableMap<UInt64, Bytes32> signedLeaves) {

    static RegionRecord empty(final Region region) {
      return new RegionRecord(region.start, Collections.emptyNavigableMap());
    }

    Optional<RegionRecord> maySign(
        final Region region, final UInt64 leaf, final Bytes32 signingRoot) {
      if (leaf.isLessThan(watermark)) {
        return Optional.empty();
      }
      final Bytes32 recordedRoot = signedLeaves.get(leaf);
      if (recordedRoot != null) {
        return recordedRoot.equals(signingRoot) ? Optional.of(this) : Optional.empty();
      }
      final TreeMap<UInt64, Bytes32> updated = new TreeMap<>(signedLeaves);
      updated.put(leaf, signingRoot);
      return Optional.of(pruned(region, updated));
    }

    private RegionRecord pruned(final Region region, final TreeMap<UInt64, Bytes32> leaves) {
      if (region.window.isEmpty()) {
        return new RegionRecord(watermark, Collections.unmodifiableNavigableMap(leaves));
      }
      final UInt64 newestLeaf = leaves.lastKey();
      final UInt64 windowStart = newestLeaf.minusMinZero(region.window.get() - 1);
      final UInt64 newWatermark = windowStart.max(watermark);
      return new RegionRecord(
          newWatermark,
          Collections.unmodifiableNavigableMap(new TreeMap<>(leaves.tailMap(newWatermark, true))));
    }
  }

  private final Map<Region, RegionRecord> regions;
  private final Optional<StartLimits> startLimits;

  private XmssLeafRecord(
      final Map<Region, RegionRecord> regions, final Optional<StartLimits> startLimits) {
    this.regions = Collections.unmodifiableMap(regions);
    this.startLimits = startLimits;
  }

  /** A record with no limits, for a key that has never signed, for example before genesis. */
  public static XmssLeafRecord empty() {
    return new XmssLeafRecord(emptyRegions(), Optional.empty());
  }

  /**
   * A record started at {@code currentSlot} for a key that may have signed with another record: it
   * refuses attestations up to the current epoch, proposer preferences up to the end of the next
   * epoch and every other per-slot message up to the current slot.
   */
  public static XmssLeafRecord startingAt(final Spec spec, final UInt64 currentSlot) {
    final UInt64 currentEpoch = spec.computeEpochAtSlot(currentSlot);
    return new XmssLeafRecord(
        emptyRegions(),
        Optional.of(
            new StartLimits(
                currentSlot,
                currentEpoch.plus(1),
                spec.computeStartSlotAtEpoch(currentEpoch.plus(2)))));
  }

  /**
   * The record for a key that has none, at {@code currentTimeSeconds}: {@link #empty()} before
   * genesis, as no key can have signed yet, and {@link #startingAt(Spec, UInt64)} the current slot
   * from genesis on.
   */
  public static XmssLeafRecord newRecord(
      final Spec spec, final UInt64 genesisTimeSeconds, final UInt64 currentTimeSeconds) {
    if (currentTimeSeconds.isLessThan(genesisTimeSeconds)) {
      return empty();
    }
    return startingAt(spec, spec.getCurrentSlot(currentTimeSeconds, genesisTimeSeconds));
  }

  private static Map<Region, RegionRecord> emptyRegions() {
    final Map<Region, RegionRecord> regions = new EnumMap<>(Region.class);
    for (final Region region : Region.values()) {
      regions.put(region, RegionRecord.empty(region));
    }
    return regions;
  }

  /** The limits the record started with, if it started after genesis. */
  public Optional<StartLimits> getStartLimits() {
    return startLimits;
  }

  /**
   * Whether {@code leaf} is below the record's {@link StartLimits}: the key may have signed it with
   * an earlier record, so it must not sign it with this one.
   */
  public boolean isBeforeStart(final UInt64 leaf) {
    if (startLimits.isEmpty()) {
      return false;
    }
    final StartLimits limits = startLimits.get();
    return switch (Region.of(leaf)) {
      case ATTESTATION ->
          leaf.minus(Region.ATTESTATION.start).isLessThan(limits.firstAttestationEpoch());
      case PER_SLOT -> {
        final UInt64 offsetInRegion = leaf.minus(Region.PER_SLOT.start);
        final UInt64 slot = offsetInRegion.dividedBy(XMSS_LEAVES_PER_SLOT);
        final boolean isPreferences =
            offsetInRegion.mod(XMSS_LEAVES_PER_SLOT).equals(LEAF_OFFSET_PROPOSER_PREFERENCES);
        yield slot.isLessThanOrEqualTo(limits.slot())
            || (isPreferences && slot.isLessThan(limits.firstPreferencesSlot()));
      }
      case RESERVED, BUILDER_BID -> false;
    };
  }

  /**
   * Whether the key may sign {@code signingRoot} at {@code leaf}: the leaf is unused, at or above
   * its region's watermark and not before the record's start limits, or was used for this same
   * signing root.
   *
   * @return the record to store before signing, or empty if signing would reuse the leaf
   */
  public Optional<XmssLeafRecord> maySign(final UInt64 leaf, final Bytes32 signingRoot) {
    if (isBeforeStart(leaf)) {
      return Optional.empty();
    }
    final Region region = Region.of(leaf);
    return regions
        .get(region)
        .maySign(region, leaf, signingRoot)
        .map(updated -> withRegion(region, updated));
  }

  /**
   * The next reserved leaf to allocate: one above the highest reserved leaf signed, so each is used
   * at most once and in increasing order. Empty once every reserved leaf has been used.
   */
  public Optional<UInt64> nextReservedLeaf() {
    final NavigableMap<UInt64, Bytes32> reserved = regions.get(Region.RESERVED).signedLeaves();
    final UInt64 next = reserved.isEmpty() ? Region.RESERVED.start : reserved.lastKey().plus(1);
    return Region.RESERVED.contains(next) ? Optional.of(next) : Optional.empty();
  }

  /** The signing root recorded at {@code leaf}, if the record still holds it. */
  public Optional<Bytes32> getSigningRoot(final UInt64 leaf) {
    return Optional.ofNullable(regions.get(Region.of(leaf)).signedLeaves().get(leaf));
  }

  private XmssLeafRecord withRegion(final Region region, final RegionRecord updated) {
    if (updated.equals(regions.get(region))) {
      return this;
    }
    final Map<Region, RegionRecord> newRegions = new EnumMap<>(regions);
    newRegions.put(region, updated);
    return new XmssLeafRecord(newRegions, startLimits);
  }

  /**
   * Encodes the record: a version byte, then a byte that is 1 if the record has start limits,
   * followed by their slot, first attestation epoch and first preferences slot, or 0 if it has
   * none. Then for each region in order its watermark, its number of signed leaves and each leaf
   * with its signing root. Integers are little-endian.
   */
  public Bytes toBytes() {
    int size = 2 + (startLimits.isPresent() ? 3 * Long.BYTES : 0);
    for (final RegionRecord region : regions.values()) {
      size +=
          Long.BYTES + Integer.BYTES + region.signedLeaves().size() * (Long.BYTES + Bytes32.SIZE);
    }
    final ByteBuffer buffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    buffer.put(VERSION);
    startLimits.ifPresentOrElse(
        limits -> {
          buffer.put((byte) 1);
          buffer.putLong(limits.slot().longValue());
          buffer.putLong(limits.firstAttestationEpoch().longValue());
          buffer.putLong(limits.firstPreferencesSlot().longValue());
        },
        () -> buffer.put((byte) 0));
    for (final Region region : Region.values()) {
      final RegionRecord record = regions.get(region);
      buffer.putLong(record.watermark().longValue());
      buffer.putInt(record.signedLeaves().size());
      record
          .signedLeaves()
          .forEach(
              (leaf, root) -> {
                buffer.putLong(leaf.longValue());
                buffer.put(root.toArrayUnsafe());
              });
    }
    return Bytes.wrap(buffer.array());
  }

  public static XmssLeafRecord fromBytes(final Bytes bytes) {
    final ByteBuffer buffer = ByteBuffer.wrap(bytes.toArrayUnsafe()).order(ByteOrder.LITTLE_ENDIAN);
    checkArgument(buffer.remaining() > 0, "Truncated XMSS leaf record");
    final byte version = buffer.get();
    checkArgument(
        version == VERSION || version == VERSION_WITHOUT_START_LIMITS,
        "Unsupported XMSS leaf record version");
    final Optional<StartLimits> startLimits =
        version == VERSION ? readStartLimits(buffer) : Optional.empty();
    final Map<Region, RegionRecord> regions = new EnumMap<>(Region.class);
    for (final Region region : Region.values()) {
      checkArgument(buffer.remaining() >= Long.BYTES + Integer.BYTES, "Truncated XMSS leaf record");
      final UInt64 watermark = UInt64.fromLongBits(buffer.getLong());
      final int count = buffer.getInt();
      checkArgument(
          count >= 0 && buffer.remaining() >= (long) count * (Long.BYTES + Bytes32.SIZE),
          "Truncated XMSS leaf record");
      checkArgument(
          region.contains(watermark) || watermark.equals(region.start.plus(region.size)),
          "XMSS leaf record watermark %s is outside its region",
          watermark);
      final TreeMap<UInt64, Bytes32> leaves = new TreeMap<>();
      for (int i = 0; i < count; i++) {
        final UInt64 leaf = UInt64.fromLongBits(buffer.getLong());
        final byte[] root = new byte[Bytes32.SIZE];
        buffer.get(root);
        checkArgument(
            region.contains(leaf) && leaf.isGreaterThanOrEqualTo(watermark),
            "XMSS leaf record holds leaf %s outside its region",
            leaf);
        leaves.put(leaf, Bytes32.wrap(root));
      }
      regions.put(
          region, new RegionRecord(watermark, Collections.unmodifiableNavigableMap(leaves)));
    }
    checkArgument(!buffer.hasRemaining(), "Trailing bytes in XMSS leaf record");
    return new XmssLeafRecord(regions, startLimits);
  }

  private static Optional<StartLimits> readStartLimits(final ByteBuffer buffer) {
    checkArgument(buffer.remaining() > 0, "Truncated XMSS leaf record");
    final byte hasStartLimits = buffer.get();
    checkArgument(
        hasStartLimits == 0 || hasStartLimits == 1, "Invalid XMSS leaf record start limits flag");
    if (hasStartLimits == 0) {
      return Optional.empty();
    }
    checkArgument(buffer.remaining() >= 3 * Long.BYTES, "Truncated XMSS leaf record");
    return Optional.of(
        new StartLimits(
            UInt64.fromLongBits(buffer.getLong()),
            UInt64.fromLongBits(buffer.getLong()),
            UInt64.fromLongBits(buffer.getLong())));
  }

  @Override
  public boolean equals(final Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof XmssLeafRecord that)) {
      return false;
    }
    return regions.equals(that.regions) && startLimits.equals(that.startLimits);
  }

  @Override
  public int hashCode() {
    return Objects.hash(regions, startLimits);
  }

  @Override
  public String toString() {
    return MoreObjects.toStringHelper(this)
        .add("regions", regions)
        .add("startLimits", startLimits)
        .toString();
  }
}
