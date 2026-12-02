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

package tech.pegasys.teku.statetransition.attestation;

import it.unimi.dsi.fastutil.ints.Int2ObjectAVLTreeMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectSortedMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.time.Duration;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.ExceptionThrowingSupplier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitlist;
import tech.pegasys.teku.infrastructure.time.SystemTimeProvider;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.SingleAttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.XmssAggregateStatement;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.EpochProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.SlotProcessingException;
import tech.pegasys.teku.spec.logic.versions.pq.crypto.ProvenStatements;
import tech.pegasys.teku.spec.logic.versions.pq.crypto.StarkProver;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.statetransition.attestation.MergedProofCache.Claim;
import tech.pegasys.teku.statetransition.attestation.MergedProofCache.MergedProof;
import tech.pegasys.teku.statetransition.pq.measurement.PqDuties;
import tech.pegasys.teku.statetransition.pq.measurement.PqMeasurement;
import tech.pegasys.teku.statetransition.pq.measurement.Workload;
import tech.pegasys.teku.statetransition.pq.timing.PqTiming;
import tech.pegasys.teku.storage.client.RecentChainData;

/**
 * The attestation pool from PQ on. A PQ attestation carries no signature: a block's attestations
 * are proven by the merged STARK proofs of the network aggregates behind them, and an aggregator
 * proves the XMSS signatures of the single attestations it aggregates.
 *
 * <p>So for each attestation data and committee, the pool keeps the single attestations' XMSS
 * signatures, by position in the committee, and the network aggregates with their proofs. An
 * aggregate can't be merged with another, since each proof covers exactly its own attesters: a
 * block takes one aggregate per committee, the one adding the most attesters not yet on chain.
 *
 * <p>Proving and merging take a recursive prover seconds, so they happen outside the pool's lock.
 * Given an async runner, the pool also proves and merges ahead of the deadlines:
 *
 * <ul>
 *   <li>It proves each committee a local validator aggregates at its collection cutoff
 *       (get_aggregation_cutoff_ms of the local aggregator's position in the aggregation
 *       committee), so the aggregator's proof is ready when its aggregate is due rather than
 *       started then.
 *   <li>With a recursive prover, a block's proof is merged incrementally. When a local validator
 *       proposes the next slot, the pool merges the timely committees' proofs at the start of this
 *       one, then, once this slot's aggregates are proven, every committee the block can include,
 *       pass after pass until nothing is left out or the slot ends. Block production then takes the
 *       largest proof merged ahead as it is, and proves and merges nothing, so the block is never
 *       late for the prover: a merge takes seconds on a small machine, and leanVM proves one
 *       request at a time, so a merge still running would hold the block up too.
 * </ul>
 *
 * <p>leanVM proves one request at a time, whichever thread it comes from, so a second proving
 * thread would not prove anything sooner. Instead, all of this runs on one runner, and block proofs
 * are merged outside the window between the collection cutoff and the aggregate due time, which is
 * left to the aggregates' proofs.
 */
public class AggregatingAttestationPoolPq extends AggregatingAttestationPool {

  private static final Logger LOG = LogManager.getLogger();

  /** Network aggregates kept per committee, none a subset of another. */
  static final int MAX_AGGREGATES_PER_COMMITTEE = 4;

  /**
   * The most proofs a recursive prover merges for a block, counting an earlier merge as one: one
   * leanVM aggregation ({@code LeanVmAggregator.MAX_CHILDREN_PER_AGGREGATE}), about a second on 16
   * cores. Committees beyond it wait for a later block.
   */
  static final int MAX_PROOFS_PER_MERGE = 16;

  /**
   * Proving single attestations ahead of a block stops this long before its deadline, the
   * collection cutoff or the block's slot, leaving time to merge what was proven: a committee of 32
   * takes up to about 700 ms to prove, and a full merge about a second.
   */
  static final long AHEAD_PROVING_MARGIN_MILLIS = 1500;

  private final StarkProver starkProver;
  private final Optional<AsyncRunner> asyncRunner;
  private final TimeProvider timeProvider;
  private final int maxProofsPerMerge;
  private final MergedProofCache mergedProofs = new MergedProofCache();
  // The committees local validators aggregate, by slot, with the aggregators when known
  private final NavigableMap<UInt64, Map<Integer, Set<UInt64>>> localAggregationDuties =
      new TreeMap<>();
  // Aggregates proven at the collection cutoff, by slot
  private final NavigableMap<UInt64, Map<PreparedKey, PreparedAggregate>> preparedAggregates =
      new TreeMap<>();
  private final NavigableMap<UInt64, Set<Bytes32>> dataRootsBySlot = new TreeMap<>();
  private final Map<Bytes32, Map<Integer, CommitteeAttestations>> committeesByDataRoot =
      new HashMap<>();
  private int size = 0;

  /** A pool that proves and merges only when asked to. */
  public AggregatingAttestationPoolPq(
      final Spec spec, final RecentChainData recentChainData, final StarkProver starkProver) {
    this(
        spec,
        recentChainData,
        starkProver,
        Optional.empty(),
        new SystemTimeProvider(),
        MAX_PROOFS_PER_MERGE);
  }

  /**
   * A pool that proves local aggregators' committees at the collection cutoff, and merges block
   * proofs ahead of local proposals, on {@code asyncRunner}, which should run one task at a time.
   */
  public AggregatingAttestationPoolPq(
      final Spec spec,
      final RecentChainData recentChainData,
      final StarkProver starkProver,
      final AsyncRunner asyncRunner,
      final TimeProvider timeProvider) {
    this(
        spec,
        recentChainData,
        starkProver,
        Optional.of(asyncRunner),
        timeProvider,
        MAX_PROOFS_PER_MERGE);
  }

  AggregatingAttestationPoolPq(
      final Spec spec,
      final RecentChainData recentChainData,
      final StarkProver starkProver,
      final Optional<AsyncRunner> asyncRunner,
      final TimeProvider timeProvider,
      final int maxProofsPerMerge) {
    super(spec, recentChainData);
    this.starkProver = starkProver;
    this.asyncRunner = asyncRunner;
    this.timeProvider = timeProvider;
    this.maxProofsPerMerge = maxProofsPerMerge;
  }

  @Override
  public synchronized int getSize() {
    return size;
  }

  /**
   * Keeps a validated single attestation's XMSS signature, or a validated network aggregate with
   * its proof. Attestations without either, such as those from blocks, can't be proven again and
   * are not kept.
   */
  @Override
  public void add(final ValidatableAttestation attestation) {
    final int kept = keep(attestation);
    // Completes the measurement of a received aggregate, now it's usable or not
    attestation
        .getPqAggregate()
        .ifPresent(message -> PqMeasurement.aggregatePooled(message, kept >= 0, kept));
  }

  /**
   * Keeps the attestation, giving how many of its attesters and proofs are new to the pool, or -1
   * when the pool can't keep it.
   */
  private synchronized int keep(final ValidatableAttestation attestation) {
    if (!(attestation.getAttestation() instanceof AttestationPq aggregate)) {
      return -1;
    }
    final Optional<Bytes32> shufflingSeed = attestation.getCommitteeShufflingSeed();
    if (shufflingSeed.isEmpty()) {
      return -1;
    }
    final AttestationData data = aggregate.getData();
    final Bytes32 dataRoot = data.hashTreeRoot();
    final int committeeIndex = aggregate.getFirstCommitteeIndex().intValue();
    final SszBitlist bits = aggregate.getAggregationBits();
    final CommitteeAttestations committee =
        committeesByDataRoot
            .computeIfAbsent(
                dataRoot,
                __ -> {
                  dataRootsBySlot
                      .computeIfAbsent(data.getSlot(), ___ -> new HashSet<>())
                      .add(dataRoot);
                  return new HashMap<>();
                })
            .computeIfAbsent(
                committeeIndex,
                __ ->
                    new CommitteeAttestations(
                        data, committeeIndex, bits.size(), shufflingSeed.get()));
    if (bits.size() != committee.committeeSize
        || !committee.shufflingSeed.equals(shufflingSeed.get())) {
      return -1;
    }
    if (attestation.getUnconvertedAttestation() instanceof SingleAttestationPq single) {
      final int position = bits.streamAllSetBits().findFirst().orElseThrow();
      if (committee.singleSignatures.putIfAbsent(
              position,
              new SingleSignature(single.getAttesterIndex().intValue(), single.getSignature()))
          == null) {
        size++;
        return 1;
      }
      return 0;
    }
    final Optional<Bytes> proof = attestation.getAggregateProof();
    if (proof.isEmpty()) {
      return -1;
    }
    final int added =
        committee.addAggregate(
            new ProvenAggregate(
                bits,
                proof.get(),
                attestation.getPqAggregate().flatMap(PqMeasurement::receivedMessage)));
    size += added;
    return added;
  }

  @Override
  public SszList<Attestation> getAttestationsForBlock(
      final BeaconState stateAtBlockSlot, final AttestationForkChecker forkChecker) {
    return getPqAttestationsForBlock(stateAtBlockSlot, forkChecker).attestations();
  }

  /**
   * The attestations for a PQ block at the state's slot, and the proof of their signatures
   * (stark.MergeProofs of each committee's proof, in body order).
   *
   * <p>Attestations are included {@code MIN_ATTESTATION_INCLUSION_DELAY_PQ} slots or more after
   * their slot, those at exactly that delay first, since only they earn the timely head reward.
   * Committees with equal data share an attestation (compute_on_chain_aggregate). The proof stays
   * within {@code MAX_STARK_PROOF_SIZE}.
   */
  @Override
  public PqBlockAttestations getPqAttestationsForBlock(
      final BeaconState stateAtBlockSlot, final AttestationForkChecker forkChecker) {
    final UInt64 blockSlot = stateAtBlockSlot.getSlot();
    final SchemaDefinitionsPq schemaDefinitions =
        SchemaDefinitionsPq.required(spec.atSlot(blockSlot).getSchemaDefinitions());
    final MergeResult merged = mergeForBlock(stateAtBlockSlot, forkChecker);
    final AttestationPqSchema attestationSchema =
        schemaDefinitions.getPqAttestationSchemas().getAttestationSchema();
    return new PqBlockAttestations(
        schemaDefinitions
            .getBeaconBlockBodySchema()
            .getAttestationsSchema()
            .createFromElements(
                merged.included().stream()
                    .<Attestation>map(
                        data ->
                            createOnChainAggregate(
                                attestationSchema, data.data(), data.committees()))
                    .toList()),
        merged.proof());
  }

  /**
   * The block's attestations and proof. When the pool merges ahead, block production proves and
   * merges nothing, see {@link #mergedAhead}; later blocks include the attesters it leaves out.
   */
  private MergeResult mergeForBlock(
      final BeaconState stateAtBlockSlot, final AttestationForkChecker forkChecker) {
    final UInt64 blockSlot = stateAtBlockSlot.getSlot();
    final boolean mergesAhead = mergesAhead();
    final List<SelectedData> selected;
    synchronized (this) {
      selected = selectForBlock(stateAtBlockSlot, forkChecker, mergesAhead);
    }
    final MergeResult merged =
        mergesAhead ? mergedAhead(blockSlot, selected) : merge(blockSlot, selected);
    recordProposalSnapshot(blockSlot, merged);
    noteProposalSelection(stateAtBlockSlot, merged);
    return merged;
  }

  /** Records what the block's proposal duty selected, for the PQ telemetry. */
  private void noteProposalSelection(final BeaconState stateAtBlockSlot, final MergeResult merged) {
    if (!PqMeasurement.isEnabled()) {
      return;
    }
    final SortedMap<UInt64, Long> claimsBySlot = new TreeMap<>();
    merged
        .included()
        .forEach(
            data ->
                claimsBySlot.merge(
                    data.data().getSlot(),
                    data.committees().stream()
                        .mapToLong(committee -> committee.claims().size())
                        .sum(),
                    Long::sum));
    // the network aggregates whose proofs the block's proof was merged from
    final List<Map<String, Object>> reusedMessages =
        merged.included().stream()
            .flatMap(data -> data.committees().stream())
            .flatMap(committee -> committee.networkMessage().stream())
            .distinct()
            .toList();
    PqDuties.proposalSelected(
        stateAtBlockSlot.getSlot(),
        // the parent's header, its state root filled in by the slot's processing
        stateAtBlockSlot.getLatestBlockHeader().hashTreeRoot(),
        merged.included().size(),
        claimsBySlot,
        merged.operationId().stream().toList(),
        reusedMessages);
  }

  /**
   * The block's attestations when the pool merges ahead, without proving or merging: those of the
   * largest proof merged ahead whose claims are all among the {@code selected} committees', as it
   * merged them, or else the first selected committee, on its own proof.
   *
   * <p>Proving a committee's single attestations takes up to about 700 ms each, and a merge a
   * second on 16 cores but several on a devnet's 8, where blocks that merged at production were
   * published 5 to 10 s into their slot, after the attestations, and were orphaned.
   */
  private MergeResult mergedAhead(final UInt64 blockSlot, final List<SelectedData> selected) {
    final Set<Claim> available = new HashSet<>();
    selected.forEach(data -> data.committees().forEach(c -> available.addAll(c.claims())));
    final Optional<MergedProof> ahead = mergedProofs.findLargestWithin(blockSlot, available);
    if (ahead.isPresent()) {
      return new MergeResult(
          ahead.get().included(),
          ahead.get().proof(),
          0,
          ahead.get().round(),
          0,
          ahead.get().operationId());
    }
    for (final SelectedData data : selected) {
      for (final SelectedCommittee committee : data.committees()) {
        if (committee.networkProof().isPresent()) {
          return new MergeResult(
              List.of(new SelectedData(data.data(), List.of(committee))),
              committee.networkProof().get(),
              0,
              0,
              0,
              Optional.empty());
        }
      }
    }
    return new MergeResult(List.of(), Bytes.EMPTY, 0, 0, 0, Optional.empty());
  }

  private List<SelectedData> selectForBlock(
      final BeaconState stateAtBlockSlot,
      final AttestationForkChecker forkChecker,
      final boolean provenOnly) {
    final UInt64 blockSlot = stateAtBlockSlot.getSlot();
    final SpecConfigPq config = SpecConfigPq.required(spec.atSlot(blockSlot).getConfig());
    final List<DataCandidate> candidates = new ArrayList<>();
    final int inclusionDelay = config.getMinAttestationInclusionDelayPq();
    if (blockSlot.isGreaterThanOrEqualTo(inclusionDelay)) {
      final UInt64 timelySlot = blockSlot.minus(inclusionDelay);
      final UInt64 earliestSlot =
          spec.computeStartSlotAtEpoch(spec.computeEpochAtSlot(blockSlot).minusMinZero(1));
      dataRootsBySlot
          .subMap(earliestSlot, true, timelySlot, true)
          .values()
          .forEach(
              dataRoots ->
                  dataRoots.forEach(
                      dataRoot ->
                          createDataCandidate(
                                  stateAtBlockSlot,
                                  forkChecker,
                                  timelySlot,
                                  committeesByDataRoot.get(dataRoot),
                                  true,
                                  provenOnly)
                              .ifPresent(candidates::add)));
    }
    candidates.sort(
        Comparator.comparing(DataCandidate::isTimely)
            .thenComparingInt(DataCandidate::newAttesterCount)
            .reversed());
    return select(stateAtBlockSlot, config, candidates);
  }

  /**
   * The committees to include, in order, with what's needed to prove and merge them unlocked: at
   * most {@code MAX_ATTESTATIONS_PQ} attestations, their proofs within {@code
   * MAX_STARK_PROOF_SIZE}.
   */
  private List<SelectedData> select(
      final BeaconState state, final SpecConfigPq config, final List<DataCandidate> candidates) {
    final List<SelectedData> selected = new ArrayList<>();
    // A recursive proof's size barely grows with its children; the stand-in's is their sum
    final boolean budgetProofSize = starkProver.isMergedProofSizeTheSumOfChildren();
    long remainingProofSize = config.getMaxStarkProofSize();
    for (final DataCandidate candidate : candidates) {
      if (selected.size() >= config.getMaxAttestationsPq()) {
        break;
      }
      final List<SelectedCommittee> included = new ArrayList<>();
      for (final CommitteeCandidate committee : candidate.committees()) {
        final long proofSize = budgetProofSize ? committee.proofSize() : 0;
        if (proofSize <= remainingProofSize) {
          included.add(committee.select(state));
          remainingProofSize -= proofSize;
        }
      }
      if (!included.isEmpty()) {
        selected.add(new SelectedData(candidate.data(), included));
      }
    }
    return selected;
  }

  /** The block's proof of the selected committees, and those it proves. */
  private MergeResult merge(final UInt64 blockSlot, final List<SelectedData> selected) {
    if (starkProver.isIncrementallyMergeable()) {
      return mergeIncrementally(blockSlot, selected, Optional.empty());
    }
    final PqMeasurement.Plan plan = PqMeasurement.plan(blockSlot);
    final List<ProvenStatements> proofs =
        selected.stream()
            .flatMap(data -> data.committees().stream())
            .map(
                committee -> {
                  final Proof proof = proveForBlock(blockSlot, committee, plan);
                  proof.ready("intermediate", committee);
                  return new ProvenStatements(List.of(committee.statement()), proof.bytes());
                })
            .toList();
    final Set<Claim> claims = new HashSet<>();
    selected.forEach(data -> data.committees().forEach(c -> claims.addAll(c.claims())));
    final Merged merged = mergeProofs(blockSlot, 1, proofs, selected, plan, Optional.empty());
    merged.operation().ready("proposal", Optional.of(claimsOf(proofs, claims, Set.of())), true);
    return new MergeResult(selected, merged.proof(), proofs.size(), 1, 0, merged.operation().id());
  }

  /**
   * Merges the selected committees' proofs into the largest proof already merged for this block
   * whose claims are all among theirs, so only new proofs are merged. Fresh proofs that share
   * claims with that earlier proof must go in, or it would prove attesters the block leaves out;
   * other fresh proofs go in, in order, while the merge has fewer than {@link #maxProofsPerMerge}
   * proofs, and the rest are left out of the block.
   *
   * <p>Single attestations are proven only until {@code provingDeadlineMillis}, if given; a
   * committee not proven by then is left out, or, if the earlier proof partly proves it, nothing is
   * merged. Each proof made is kept as an aggregate of its committee, for later merges and blocks.
   */
  private MergeResult mergeIncrementally(
      final UInt64 blockSlot,
      final List<SelectedData> selected,
      final Optional<Long> provingDeadlineMillis) {
    final Set<Claim> available = new HashSet<>();
    selected.forEach(data -> data.committees().forEach(c -> available.addAll(c.claims())));
    final Optional<MergedProof> earlier = mergedProofs.findLargestWithin(blockSlot, available);
    final Set<Claim> earlierClaims = earlier.map(MergedProof::claims).orElse(Set.of());
    final PqMeasurement.Plan plan = PqMeasurement.plan(blockSlot);
    final long overlapping =
        selected.stream()
            .flatMap(data -> data.committees().stream())
            .filter(committee -> isPartlyIn(committee.claims(), earlierClaims))
            .count();
    long optionalLeft =
        Math.max(0, maxProofsPerMerge - (earlier.isPresent() ? 1 : 0) - overlapping);

    final List<SelectedData> included = new ArrayList<>();
    final List<ProvenStatements> children = new ArrayList<>();
    final Set<Claim> claims = new HashSet<>(earlierClaims);
    final List<XmssAggregateStatement> statements = new ArrayList<>();
    earlier.ifPresent(
        proof -> {
          children.add(new ProvenStatements(proof.statements(), proof.proof()));
          statements.addAll(proof.statements());
        });
    int fresh = 0;
    int leftOut = 0;
    int unproven = 0;
    for (final SelectedData data : selected) {
      final List<SelectedCommittee> committees = new ArrayList<>();
      for (final SelectedCommittee committee : data.committees()) {
        if (earlierClaims.containsAll(committee.claims())) {
          committees.add(committee);
          continue;
        }
        final boolean required = isPartlyIn(committee.claims(), earlierClaims);
        if (!required && optionalLeft <= 0) {
          leftOut++;
          continue;
        }
        final Optional<Bytes> proof = proofFor(blockSlot, committee, provingDeadlineMillis, plan);
        if (proof.isEmpty()) {
          if (required) {
            LOG.debug(
                "Not merging ahead of the block at slot {}: out of time to prove a committee",
                blockSlot);
            return new MergeResult(List.of(), Bytes.EMPTY, 0, 0, 0, Optional.empty());
          }
          unproven++;
          continue;
        }
        if (!required) {
          optionalLeft--;
        }
        committees.add(committee);
        children.add(new ProvenStatements(List.of(committee.statement()), proof.get()));
        claims.addAll(committee.claims());
        statements.add(committee.statement());
        fresh++;
      }
      if (!committees.isEmpty()) {
        included.add(new SelectedData(data.data(), committees));
      }
    }
    if (leftOut > 0 || unproven > 0) {
      LOG.debug(
          "Leaving {} committee proofs out of the block at slot {} to merge at most {}, and {}"
              + " out of time to prove",
          leftOut,
          blockSlot,
          maxProofsPerMerge,
          unproven);
    }
    if (fresh == 0) {
      return new MergeResult(
          included,
          earlier.map(MergedProof::proof).orElse(Bytes.EMPTY),
          0,
          earlier.map(MergedProof::round).orElse(0),
          0,
          earlier.flatMap(MergedProof::operationId));
    }

    final int round = earlier.map(MergedProof::round).orElse(0) + 1;
    final Merged merged =
        mergeProofs(
            blockSlot, round, children, included, plan, earlier.flatMap(MergedProof::operationId));
    mergedProofs.add(
        blockSlot,
        new MergedProof(
            claims, statements, merged.proof(), round, included, merged.operation().id()));
    merged
        .operation()
        .ready("proposal", Optional.of(claimsOf(children, claims, earlierClaims)), true);
    return new MergeResult(
        included, merged.proof(), fresh, round, leftOut, merged.operation().id());
  }

  /**
   * A committee's proof for a block: its network proof, or proved now from its single attestations
   * and kept as an aggregate, unless {@code provingDeadlineMillis} has passed.
   */
  private Optional<Bytes> proofFor(
      final UInt64 blockSlot,
      final SelectedCommittee committee,
      final Optional<Long> provingDeadlineMillis,
      final PqMeasurement.Plan plan) {
    if (committee.networkProof().isPresent()) {
      return committee.networkProof();
    }
    if (provingDeadlineMillis.isPresent()
        && timeProvider.getTimeInMillis().longValue() >= provingDeadlineMillis.get()) {
      return Optional.empty();
    }
    final Proof proof = proveForBlock(blockSlot, committee, plan);
    keepProvenAggregate(committee, proof.bytes());
    proof.ready("intermediate", committee);
    return Optional.of(proof.bytes());
  }

  /**
   * Keeps the proof of a committee's single attestations as an aggregate, so later merges and
   * blocks include it without proving it again, unless the committee has since been pruned.
   */
  private synchronized void keepProvenAggregate(
      final SelectedCommittee committee, final Bytes proof) {
    final CommitteeAttestations source = committee.source();
    final Map<Integer, CommitteeAttestations> committees =
        committeesByDataRoot.get(source.data.hashTreeRoot());
    // CommitteeAttestations is compared by identity: a pruned one may have been replaced
    if (committees == null || !source.equals(committees.get(source.committeeIndex))) {
      return;
    }
    size +=
        source.addAggregate(
            new ProvenAggregate(
                source.toAggregationBits(committee.bits()), proof, Optional.empty()));
  }

  /** Whether block proofs are merged ahead of local proposals, so block production proves none. */
  private boolean mergesAhead() {
    return asyncRunner.isPresent() && starkProver.isIncrementallyMergeable();
  }

  /**
   * Merges the proofs of the {@code included} attestations, timed as merge round {@code round} for
   * the block when there are several.
   *
   * @param baseline the operation that made the earlier merged proof among the children, if any
   */
  private Merged mergeProofs(
      final UInt64 blockSlot,
      final int round,
      final List<ProvenStatements> children,
      final List<SelectedData> included,
      final PqMeasurement.Plan plan,
      final Optional<String> baseline) {
    if (children.size() < 2) {
      // a single proof is used as it is, without a backend call
      return new Merged(starkProver.mergeProofs(children), PqMeasurement.Operation.NOOP);
    }
    final Map<String, Object> fields = new LinkedHashMap<>();
    fields.put("input_proof_count", children.size());
    fields.put("records", included.size());
    fields.put("claims", claimSum(children));
    final PqMeasurement.Operation operation =
        PqMeasurement.operation(
            () ->
                Workload.merge(
                    plan,
                    included.stream().map(data -> data.data().getSlot()).toList(),
                    children.size(),
                    (int)
                        children.stream()
                            .flatMap(child -> child.statements().stream())
                            .map(XmssAggregateStatement::message)
                            .distinct()
                            .count(),
                    baseline));
    final Bytes proof =
        PqTiming.job("initial", blockSlot, proposalReferenceSlot(blockSlot), round)
            .run(fields, () -> operation.run(() -> starkProver.mergeProofs(children)));
    return new Merged(proof, operation);
  }

  private static int claimSum(final List<ProvenStatements> children) {
    return children.stream()
        .mapToInt(c -> c.statements().stream().mapToInt(st -> st.pubkeys().size()).sum())
        .sum();
  }

  /** A merge's claim counts: its output is the union of its children's claims. */
  private static PqMeasurement.Claims claimsOf(
      final List<ProvenStatements> children,
      final Set<Claim> claims,
      final Set<Claim> baselineClaims) {
    return new PqMeasurement.Claims(
        claimSum(children),
        claims.size(),
        baselineClaims.size(),
        claims.size(),
        claims.size() - baselineClaims.size());
  }

  private void recordProposalSnapshot(final UInt64 blockSlot, final MergeResult merged) {
    final Map<String, Object> fields = new LinkedHashMap<>();
    if (!merged.proof().isEmpty()) {
      fields.put("proof_id", PqTiming.proofId(merged.proof()));
      fields.put("records", merged.included().size());
      fields.put(
          "claims",
          merged.included().stream()
              .flatMap(data -> data.committees().stream())
              .mapToInt(committee -> committee.claims().size())
              .sum());
    }
    PqTiming.job(
            "initial", blockSlot, proposalReferenceSlot(blockSlot), Math.max(1, merged.round()))
        .emit("proposal_snapshot", merged.proof().isEmpty() ? "no_candidate" : "candidate", fields);
  }

  /** The vote slot whose committees are timely in a block at {@code blockSlot}. */
  private UInt64 proposalReferenceSlot(final UInt64 blockSlot) {
    return blockSlot.minusMinZero(
        SpecConfigPq.required(spec.atSlot(blockSlot).getConfig())
            .getMinAttestationInclusionDelayPq());
  }

  private static boolean isPartlyIn(final Set<Claim> claims, final Set<Claim> others) {
    return !others.isEmpty()
        && !others.containsAll(claims)
        && claims.stream().anyMatch(others::contains);
  }

  /** A committee's proof for a block: its network proof, or proved now from its signatures. */
  private Proof proveForBlock(
      final UInt64 blockSlot, final SelectedCommittee committee, final PqMeasurement.Plan plan) {
    return prove(
        committee,
        PqTiming.job("fallback", blockSlot, proposalReferenceSlot(blockSlot)),
        Map.of("signatures", committee.signatures().size()),
        Optional.of(plan));
  }

  /**
   * The committee's network proof, or one proved now from its single attestations, for its
   * aggregation duty when {@code plan} is empty, or for a block proof.
   */
  private Proof prove(
      final SelectedCommittee committee,
      final PqTiming.Job job,
      final Map<String, Object> fields,
      final Optional<PqMeasurement.Plan> plan) {
    if (committee.networkProof().isPresent()) {
      return new Proof(committee.networkProof().get(), PqMeasurement.Operation.NOOP);
    }
    final PqMeasurement.Operation operation =
        PqMeasurement.operation(
            () ->
                Workload.committee(
                    committee.source().data.getSlot(),
                    committee.committeeIndex(),
                    committee.committeesPerSlot(),
                    committee.committeeSize(),
                    committee.signatures().size(),
                    plan));
    final Bytes proof =
        job.run(
            fields,
            () ->
                operation.run(
                    () ->
                        starkProver.proveAggregates(
                            List.of(committee.statement()), List.of(committee.signatures()))));
    return new Proof(proof, operation);
  }

  /**
   * Merges the proofs for a block at {@code blockSlot} ahead of it, if a local validator proposes
   * it, so that block production only merges what arrives after. Called at the start of the slot
   * before, on the async runner.
   *
   * <ol>
   *   <li>At once, the timely committees': their aggregates are in by then, and the block in
   *       between can't include them, so the merged proof stays usable.
   *   <li>Once this slot's aggregates are due, and so proven, every committee the block can
   *       include, built on the first merge. The block in between is in by then, so what it
   *       included is left out. Each pass merges at most {@link #maxProofsPerMerge} proofs, and
   *       passes go on while one left committees out and another fits before the block's slot.
   * </ol>
   *
   * <p>Single attestations are proven only until {@link #AHEAD_PROVING_MARGIN_MILLIS} before the
   * collection cutoff in the first step, so the aggregates are proven on time, and before the
   * block's slot in the second, so block production doesn't wait for the prover.
   */
  SafeFuture<Void> prepareBlockProof(final UInt64 blockSlot) {
    if (asyncRunner.isEmpty() || !isPq(blockSlot)) {
      return SafeFuture.COMPLETE;
    }
    final AsyncRunner runner = asyncRunner.get();
    final UInt64 slot = blockSlot.decrement();
    return recentChainData
        .isBlockProposerConnected(blockSlot)
        .thenCompose(
            isProposing -> {
              if (!isProposing) {
                return SafeFuture.COMPLETE;
              }
              return withHeadState(
                      headState -> {
                        final List<SelectedData> timely;
                        synchronized (this) {
                          timely = selectTimely(blockSlot, headState);
                        }
                        return mergeAhead(
                                blockSlot,
                                timely,
                                slotStartMillis(slot)
                                    + aggregationCutoffMillis(slot)
                                    - AHEAD_PROVING_MARGIN_MILLIS)
                            .leftOut();
                      })
                  .thenCompose(
                      __ ->
                          runner.getDelayedFuture(
                              untilSlotOffset(slot, spec.getAggregateDueMillis(slot))))
                  .thenCompose(__ -> mergeAheadUntilTheBlock(blockSlot));
            });
  }

  /** Merges passes of every committee the block can include until none is left out. */
  private SafeFuture<Void> mergeAheadUntilTheBlock(final UInt64 blockSlot) {
    final long start = timeProvider.getTimeInMillis().longValue();
    return withHeadState(
            headState ->
                mergeAhead(
                        blockSlot,
                        selectForBlockAhead(blockSlot, headState),
                        slotStartMillis(blockSlot) - AHEAD_PROVING_MARGIN_MILLIS)
                    .leftOut())
        .thenCompose(
            leftOut -> {
              final long now = timeProvider.getTimeInMillis().longValue();
              final long blockSlotStart = slotStartMillis(blockSlot);
              // Another pass would take about as long as this one
              if (leftOut > 0 && now + (now - start) < blockSlotStart) {
                return mergeAheadUntilTheBlock(blockSlot);
              }
              return SafeFuture.COMPLETE;
            });
  }

  /**
   * Runs {@code merge} with the head state on the async runner, so that merges happen in order with
   * the aggregates' proofs, and gives the committees it left out.
   */
  private SafeFuture<Integer> withHeadState(final MergeWithHeadState merge) {
    final AsyncRunner runner = asyncRunner.orElseThrow();
    return recentChainData
        .getBestState()
        .map(
            state ->
                state.thenCompose(
                    headState ->
                        runner.runAsync(
                            (ExceptionThrowingSupplier<Integer>) () -> merge.merge(headState))))
        .orElse(SafeFuture.completedFuture(0));
  }

  @FunctionalInterface
  private interface MergeWithHeadState {
    /** Merges, and gives the committees left out. */
    int merge(BeaconState headState) throws Exception;
  }

  private MergeResult mergeAhead(
      final UInt64 blockSlot, final List<SelectedData> selected, final long provingDeadlineMillis) {
    return mergeAhead(blockSlot, selected, Optional.of(provingDeadlineMillis));
  }

  private MergeResult mergeAhead(
      final UInt64 blockSlot,
      final List<SelectedData> selected,
      final Optional<Long> provingDeadlineMillis) {
    if (selected.isEmpty()) {
      return new MergeResult(List.of(), Bytes.EMPTY, 0, 0, 0, Optional.empty());
    }
    final long start = System.currentTimeMillis();
    final MergeResult merged = mergeIncrementally(blockSlot, selected, provingDeadlineMillis);
    if (merged.merged() > 0) {
      LOG.info(
          "Merged {} committee proofs ahead of the block at slot {}, {} in all, in {} ms",
          merged.merged(),
          blockSlot,
          merged.included().stream().mapToInt(data -> data.committees().size()).sum(),
          System.currentTimeMillis() - start);
    }
    return merged;
  }

  /** Every committee a block at {@code blockSlot} can include, from the head state. */
  private List<SelectedData> selectForBlockAhead(
      final UInt64 blockSlot, final BeaconState headState)
      throws SlotProcessingException, EpochProcessingException {
    final BeaconState stateAtBlockSlot =
        headState.getSlot().isLessThan(blockSlot)
            ? spec.processSlots(headState, blockSlot)
            : headState;
    synchronized (this) {
      return selectForBlock(
          stateAtBlockSlot, new AttestationForkChecker(spec, stateAtBlockSlot), false);
    }
  }

  /**
   * For PQ timing experiments: proves the single attestations of a committee at {@code slot}, for
   * the data most of them voted for, as an aggregator would. Network aggregates are left out, as
   * they need no proving. Empty when the committee has no single attestations.
   */
  public Optional<MeasuredProof> proveCommitteeForMeasurement(
      final UInt64 slot, final int committeeIndex) {
    final Optional<CommitteeCandidate> maybeCandidate;
    synchronized (this) {
      maybeCandidate =
          dataRootsBySlot.getOrDefault(slot, Set.of()).stream()
              .map(committeesByDataRoot::get)
              .filter(Objects::nonNull)
              .map(committees -> committees.get(committeeIndex))
              .filter(Objects::nonNull)
              .flatMap(committee -> committee.getAllCandidates().stream())
              .filter(candidate -> candidate.networkProof.isEmpty())
              .max(Comparator.comparingInt(CommitteeCandidate::attesterCount));
    }
    if (maybeCandidate.isEmpty()) {
      return Optional.empty();
    }
    final CommitteeCandidate candidate = maybeCandidate.get();
    return retrieveStateForAttestation(candidate.committee().data)
        .map(
            state -> {
              final SelectedCommittee selected;
              synchronized (this) {
                selected = candidate.select(state);
              }
              final Map<String, Object> fields = new LinkedHashMap<>();
              fields.put("committee", selected.committeeIndex());
              fields.put("signatures", selected.signatures().size());
              fields.put("committee_size", selected.committeeSize());
              final Proof proof =
                  prove(selected, PqTiming.job("committee", slot, slot), fields, Optional.empty());
              proof.ready("committee", selected);
              return new MeasuredProof(
                  List.of(selected.statement()), proof.bytes(), selected.claims().size(), 1, 0);
            });
  }

  /**
   * For PQ timing experiments: the merge ahead of a block at {@code blockSlot}, as if a local
   * validator proposed it. Empty when there is nothing to merge.
   */
  public Optional<MeasuredProof> mergeAheadForMeasurement(
      final UInt64 blockSlot, final BeaconState headState) {
    final List<SelectedData> timely;
    synchronized (this) {
      timely = selectTimely(blockSlot, headState);
    }
    return MeasuredProof.of(mergeAhead(blockSlot, timely, Optional.empty()));
  }

  /**
   * For PQ timing experiments: one pass of the merge of every committee the block at {@code
   * blockSlot} can include, as the pool makes once the aggregates are due. Empty when there is
   * nothing new to merge.
   */
  public Optional<MeasuredProof> mergeEveryCommitteeAheadForMeasurement(
      final UInt64 blockSlot, final BeaconState headState) {
    final List<SelectedData> selected;
    try {
      selected = selectForBlockAhead(blockSlot, headState);
    } catch (final SlotProcessingException | EpochProcessingException e) {
      LOG.debug("Could not process the head state to slot {}", blockSlot, e);
      return Optional.empty();
    }
    final MergeResult merged = mergeAhead(blockSlot, selected, Optional.empty());
    return merged.merged() > 0 ? MeasuredProof.of(merged) : Optional.empty();
  }

  /**
   * For PQ timing experiments: the attestations' proof for a block at the state's slot, as block
   * production merges it. Empty when there is nothing to include.
   */
  public Optional<MeasuredProof> mergeForBlockMeasurement(final BeaconState stateAtBlockSlot) {
    return MeasuredProof.of(
        mergeForBlock(stateAtBlockSlot, new AttestationForkChecker(spec, stateAtBlockSlot)));
  }

  /**
   * A proof made for a PQ timing experiment, which is never published.
   *
   * @param statements what the proof proves, to verify it
   * @param claims the attesters it proves
   * @param records the attestations it covers
   * @param round how many merges built it, 0 for a committee proof
   */
  public record MeasuredProof(
      List<XmssAggregateStatement> statements, Bytes proof, int claims, int records, int round) {

    private static Optional<MeasuredProof> of(final MergeResult merged) {
      if (merged.proof().isEmpty()) {
        return Optional.empty();
      }
      final List<SelectedCommittee> committees =
          merged.included().stream().flatMap(data -> data.committees().stream()).toList();
      return Optional.of(
          new MeasuredProof(
              committees.stream().map(SelectedCommittee::statement).toList(),
              merged.proof(),
              committees.stream().mapToInt(committee -> committee.claims().size()).sum(),
              merged.included().size(),
              merged.round()));
    }
  }

  /**
   * The committees with attesters at the block's timely slot, by attesters. The head state gives
   * their statements; their validity for the block is checked when it is produced.
   */
  private List<SelectedData> selectTimely(final UInt64 blockSlot, final BeaconState headState) {
    final SpecConfigPq config = SpecConfigPq.required(spec.atSlot(blockSlot).getConfig());
    final UInt64 timelySlot = blockSlot.minusMinZero(config.getMinAttestationInclusionDelayPq());
    final AttestationForkChecker forkChecker = new AttestationForkChecker(spec, headState);
    final List<DataCandidate> candidates = new ArrayList<>();
    dataRootsBySlot
        .getOrDefault(timelySlot, Set.of())
        .forEach(
            dataRoot ->
                createDataCandidate(
                        headState,
                        forkChecker,
                        timelySlot,
                        committeesByDataRoot.get(dataRoot),
                        false,
                        false)
                    .ifPresent(candidates::add));
    candidates.sort(Comparator.comparingInt(DataCandidate::newAttesterCount).reversed());
    return select(headState, config, candidates);
  }

  private Optional<DataCandidate> createDataCandidate(
      final BeaconState stateAtBlockSlot,
      final AttestationForkChecker forkChecker,
      final UInt64 timelySlot,
      final Map<Integer, CommitteeAttestations> committees,
      final boolean validate,
      final boolean provenOnly) {
    if (committees == null || committees.isEmpty()) {
      return Optional.empty();
    }
    final AttestationData data = committees.values().iterator().next().data;
    if (validate && spec.validateAttestation(stateAtBlockSlot, data).isPresent()) {
      return Optional.empty();
    }
    final List<CommitteeCandidate> committeeCandidates = new ArrayList<>();
    int newAttesters = 0;
    for (final CommitteeAttestations committee : new TreeMap<>(committees).values()) {
      if (!forkChecker.isFromCorrectFork(committee.shufflingSeed)) {
        continue;
      }
      final Optional<CommitteeCandidate> best = committee.getBestCandidate(true, provenOnly);
      if (best.isPresent()) {
        committeeCandidates.add(best.get());
        newAttesters += best.get().newAttesterCount();
      }
    }
    if (committeeCandidates.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        new DataCandidate(
            data, data.getSlot().equals(timelySlot), newAttesters, committeeCandidates));
  }

  /** compute_on_chain_aggregate: the committees' aggregation bits, in committee order. */
  private AttestationPq createOnChainAggregate(
      final AttestationPqSchema schema,
      final AttestationData data,
      final List<SelectedCommittee> committees) {
    final IntList setBits = new IntArrayList();
    final int[] committeeIndices = new int[committees.size()];
    int offset = 0;
    for (int i = 0; i < committees.size(); i++) {
      final SelectedCommittee committee = committees.get(i);
      committeeIndices[i] = committee.committeeIndex();
      final int committeeOffset = offset;
      committee.bits().stream().forEach(position -> setBits.add(committeeOffset + position));
      offset += committee.committeeSize();
    }
    return schema.create(
        schema.getAggregationBitsSchema().ofBits(offset, setBits.toIntArray()),
        data,
        schema.getCommitteeBitsSchema().orElseThrow().ofBits(committeeIndices));
  }

  @Override
  public synchronized Optional<Attestation> createAggregateFor(
      final Bytes32 attestationHashTreeRoot, final Optional<UInt64> committeeIndex) {
    return findCommittee(attestationHashTreeRoot, committeeIndex)
        .flatMap(committee -> committee.getBestCandidate(false))
        .map(candidate -> candidate.toAttestation(getAttestationSchema(candidate)));
  }

  /**
   * The aggregate for the data and committee with the proof of its signatures, as an aggregator
   * publishes it: the one proven at the collection cutoff, or else one proven now from the single
   * attestations.
   *
   * <p>Empty when it would be redundant (should_broadcast_aggregate): a network aggregate with the
   * same data and committee already includes all of its attesters, so gossip would ignore it. The
   * pool drops a network aggregate that another kept one includes, so the check loses nothing
   * there; one dropped beyond {@link #MAX_AGGREGATES_PER_COMMITTEE} can let a redundant aggregate
   * through, which gossip then ignores. Empty too with no single attestations to aggregate.
   */
  @Override
  public SafeFuture<Optional<PqAggregate>> createPqAggregateFor(
      final Bytes32 attestationHashTreeRoot, final UInt64 committeeIndex) {
    final Optional<CommitteeCandidate> singles;
    final Optional<PreparedAggregate> prepared;
    final UInt64 slot;
    synchronized (this) {
      final Optional<CommitteeAttestations> committee =
          findCommittee(attestationHashTreeRoot, Optional.of(committeeIndex));
      if (committee.isEmpty()) {
        LOG.debug(
            "No aggregate for committee {}: no attestations for data {}",
            committeeIndex,
            attestationHashTreeRoot);
        return SafeFuture.completedFuture(Optional.empty());
      }
      slot = committee.get().data.getSlot();
      singles = committee.get().getSinglesCandidate();
      prepared =
          Optional.ofNullable(preparedAggregates.get(committee.get().data.getSlot()))
              .map(
                  bySlot ->
                      bySlot.get(
                          new PreparedKey(attestationHashTreeRoot, committeeIndex.intValue())));
      final Optional<BitSet> attesters =
          prepared.map(PreparedAggregate::bits).or(() -> singles.map(c -> c.bits));
      if (attesters.isEmpty()) {
        LOG.debug(
            "No aggregate for committee {} at slot {}: no single attestations",
            committeeIndex,
            committee.get().data.getSlot());
        PqDuties.committeeEnded(
            committee.get().data.getSlot(), committeeIndex.intValue(), "no_inputs", "no_inputs");
        return SafeFuture.completedFuture(Optional.empty());
      }
      if (committee.get().hasAggregateCovering(attesters.get())) {
        LOG.debug(
            "No aggregate for committee {} at slot {}: a received one includes its {} attesters",
            committeeIndex,
            committee.get().data.getSlot(),
            attesters.get().cardinality());
        PqDuties.committeeEnded(
            committee.get().data.getSlot(),
            committeeIndex.intValue(),
            "suppressed",
            "already_covered");
        return SafeFuture.completedFuture(Optional.empty());
      }
    }
    if (prepared.isEmpty()) {
      // collected now, nothing having been prepared at the cutoff for this data
      final int attesterCount = singles.orElseThrow().attesterCount();
      PqDuties.committeeCollected(
          singles.get().committee().data.getSlot(),
          committeeIndex.intValue(),
          attesterCount,
          attesterCount);
      return proveForDuty(slot, committeeIndex, singles.orElseThrow());
    }
    return prepared
        .get()
        .aggregate()
        .thenApply(Optional::of)
        .exceptionallyCompose(
            error -> {
              LOG.debug("Proving an aggregate at the collection cutoff failed", error);
              if (singles.isEmpty()) {
                PqDuties.committeeEnded(slot, committeeIndex.intValue(), "failed", "backend_error");
                return SafeFuture.completedFuture(Optional.empty());
              }
              return proveForDuty(slot, committeeIndex, singles.get());
            });
  }

  /**
   * Proves the candidate's aggregate now, for the committee duty at {@code slot}: failed when there
   * is no state to prove it with. A proving error fails the returned future.
   */
  private SafeFuture<Optional<PqAggregate>> proveForDuty(
      final UInt64 slot, final UInt64 committeeIndex, final CommitteeCandidate candidate) {
    return SafeFuture.of(() -> proveAggregate(candidate))
        .thenPeek(
            aggregate -> {
              if (aggregate.isEmpty()) {
                PqDuties.committeeEnded(slot, committeeIndex.intValue(), "failed", "missing_state");
              }
            });
  }

  /** The candidate's aggregate with its proof, proven now unless it's a network aggregate. */
  private Optional<PqAggregate> proveAggregate(final CommitteeCandidate candidate) {
    return retrieveStateForAttestation(candidate.committee().data)
        .map(
            state -> {
              final SelectedCommittee selected;
              synchronized (this) {
                selected = candidate.select(state);
              }
              final UInt64 slot = candidate.committee().data.getSlot();
              final Map<String, Object> fields = new LinkedHashMap<>();
              fields.put("committee", selected.committeeIndex());
              fields.put("signatures", selected.signatures().size());
              fields.put("committee_size", selected.committeeSize());
              final Proof proof =
                  prove(selected, PqTiming.job("committee", slot, slot), fields, Optional.empty());
              final PqAggregate aggregate =
                  new PqAggregate(
                      candidate.toAttestation(getAttestationSchema(candidate)), proof.bytes());
              PqMeasurement.aggregateProved(proof.bytes(), proof.operation());
              proof.ready("committee", selected);
              return aggregate;
            });
  }

  /**
   * @param validatorIndex the aggregator, whose position in the aggregation committee sets its
   *     collection cutoff; when unknown, the aggregator is taken to be the first
   */
  @Override
  public synchronized void onLocalAggregationDuty(
      final UInt64 slot, final UInt64 committeeIndex, final Optional<UInt64> validatorIndex) {
    final Set<UInt64> aggregators =
        localAggregationDuties
            .computeIfAbsent(slot, __ -> new HashMap<>())
            .computeIfAbsent(committeeIndex.intValue(), __ -> new HashSet<>());
    validatorIndex.ifPresent(aggregators::add);
  }

  /**
   * The committees local validators aggregate in {@code slot}, by the collection cutoff position of
   * each: the earliest position of its local aggregators, as the validator client aggregates a
   * committee with its earliest aggregator. 0 when no aggregator is known or the state can't say.
   */
  private Map<Integer, Set<Integer>> localCommitteesByPosition(
      final UInt64 slot, final Optional<BeaconState> state) {
    final Map<Integer, Set<UInt64>> duties;
    synchronized (this) {
      duties = new HashMap<>(localAggregationDuties.getOrDefault(slot, Map.of()));
    }
    final Optional<AttestationUtilPq> attestationUtil =
        spec.atSlot(slot).getAttestationUtil() instanceof AttestationUtilPq util
            ? Optional.of(util)
            : Optional.empty();
    final Map<Integer, Set<Integer>> byPosition = new TreeMap<>();
    duties.forEach(
        (committeeIndex, aggregators) -> {
          int position = 0;
          if (state.isPresent() && attestationUtil.isPresent() && !aggregators.isEmpty()) {
            try {
              position =
                  aggregators.stream()
                      .flatMap(
                          aggregator ->
                              attestationUtil
                                  .get()
                                  .getAggregatorPosition(
                                      state.get(), slot, UInt64.valueOf(committeeIndex), aggregator)
                                  .stream())
                      .min(Integer::compare)
                      .orElse(0);
            } catch (final IllegalArgumentException e) {
              LOG.debug("No aggregation committee for slot {} in the head state", slot, e);
            }
          }
          byPosition.computeIfAbsent(position, __ -> new HashSet<>()).add(committeeIndex);
        });
    return byPosition;
  }

  /**
   * Schedules each committee a local validator aggregates in {@code slot} to be proven at its
   * collection cutoff, get_aggregation_cutoff_ms of its aggregator's position.
   */
  private void scheduleAggregatePreparation(final AsyncRunner runner, final UInt64 slot) {
    recentChainData
        .getBestState()
        .map(state -> state.thenApply(Optional::of))
        .orElse(SafeFuture.completedFuture(Optional.empty()))
        .exceptionally(
            error -> {
              LOG.debug("No head state for the aggregators' positions at slot {}", slot, error);
              return Optional.empty();
            })
        .thenAccept(
            state ->
                localCommitteesByPosition(slot, state)
                    .forEach(
                        (position, committees) ->
                            runner
                                .runAfterDelay(
                                    () -> prepareAggregates(slot, committees),
                                    untilSlotOffset(
                                        slot, spec.getAggregationCutoffMillis(slot, position)))
                                .finishError(LOG)))
        .finishError(LOG);
  }

  /** {@link #prepareAggregates(UInt64, Set)} for every committee local validators aggregate. */
  void prepareAggregates(final UInt64 slot) {
    final Set<Integer> committees;
    synchronized (this) {
      committees = Set.copyOf(localAggregationDuties.getOrDefault(slot, Map.of()).keySet());
    }
    prepareAggregates(slot, committees);
  }

  /**
   * At a collection cutoff of {@code slot}, proves the aggregate of each of the {@code committees},
   * from the single attestations of the data most of the committee voted for, unless a network
   * aggregate already includes all of them (should_broadcast_aggregate). {@link
   * #createPqAggregateFor} then gives it, or waits for it, rather than proving again.
   */
  void prepareAggregates(final UInt64 slot, final Set<Integer> committees) {
    final List<CommitteeCandidate> candidates = new ArrayList<>();
    final List<SafeFuture<PqAggregate>> futures = new ArrayList<>();
    synchronized (this) {
      for (final int committeeIndex : committees) {
        final Optional<Map.Entry<Bytes32, CommitteeCandidate>> best =
            dataRootsBySlot.getOrDefault(slot, Set.of()).stream()
                .flatMap(
                    dataRoot ->
                        Optional.ofNullable(committeesByDataRoot.get(dataRoot))
                            .map(byCommitteeIndex -> byCommitteeIndex.get(committeeIndex))
                            .flatMap(CommitteeAttestations::getSinglesCandidate)
                            .map(candidate -> Map.entry(dataRoot, candidate))
                            .stream())
                .max(Comparator.comparingInt(entry -> entry.getValue().attesterCount()));
        final int attesterCount = best.map(entry -> entry.getValue().attesterCount()).orElse(0);
        PqDuties.committeeCollected(slot, committeeIndex, attesterCount, attesterCount);
        if (best.isEmpty()
            || best.get().getValue().committee().hasAggregateCovering(best.get().getValue().bits)) {
          continue;
        }
        final SafeFuture<PqAggregate> future = new SafeFuture<>();
        preparedAggregates
            .computeIfAbsent(slot, __ -> new HashMap<>())
            .put(
                new PreparedKey(best.get().getKey(), committeeIndex),
                new PreparedAggregate((BitSet) best.get().getValue().bits.clone(), future));
        candidates.add(best.get().getValue());
        futures.add(future);
      }
    }
    for (int i = 0; i < candidates.size(); i++) {
      final CommitteeCandidate candidate = candidates.get(i);
      final SafeFuture<PqAggregate> future = futures.get(i);
      try {
        final long start = System.currentTimeMillis();
        final Optional<PqAggregate> aggregate = proveAggregate(candidate);
        if (aggregate.isEmpty()) {
          future.completeExceptionally(
              new IllegalStateException("No state for the attestation's committee"));
          continue;
        }
        future.complete(aggregate.get());
        LOG.debug(
            "Proved the aggregate of committee {} at slot {} with {} attesters in {} ms",
            candidate.committee().committeeIndex,
            slot,
            candidate.attesterCount(),
            System.currentTimeMillis() - start);
      } catch (final RuntimeException e) {
        future.completeExceptionally(e);
      }
    }
  }

  private Optional<CommitteeAttestations> findCommittee(
      final Bytes32 dataRoot, final Optional<UInt64> committeeIndex) {
    final Map<Integer, CommitteeAttestations> committees = committeesByDataRoot.get(dataRoot);
    if (committees == null) {
      return Optional.empty();
    }
    if (committeeIndex.isPresent()) {
      return Optional.ofNullable(committees.get(committeeIndex.get().intValue()));
    }
    return committees.values().stream()
        .max(
            Comparator.comparingInt(
                committee ->
                    committee
                        .getBestCandidate(false)
                        .map(CommitteeCandidate::attesterCount)
                        .orElse(0)));
  }

  private AttestationPqSchema getAttestationSchema(final CommitteeCandidate candidate) {
    return SchemaDefinitionsPq.required(
            spec.atSlot(candidate.committee().data.getSlot()).getSchemaDefinitions())
        .getPqAttestationSchemas()
        .getAttestationSchema();
  }

  @Override
  public synchronized List<Attestation> getAttestations(
      final Optional<UInt64> maybeSlot, final Optional<UInt64> maybeCommitteeIndex) {
    final List<Attestation> attestations = new ArrayList<>();
    final Map<UInt64, Set<Bytes32>> dataRoots =
        maybeSlot
            .<Map<UInt64, Set<Bytes32>>>map(slot -> dataRootsBySlot.subMap(slot, true, slot, true))
            .orElse(dataRootsBySlot);
    dataRoots
        .values()
        .forEach(
            roots ->
                roots.forEach(
                    root ->
                        committeesByDataRoot.get(root).values().stream()
                            .filter(
                                committee ->
                                    maybeCommitteeIndex
                                        .map(index -> index.intValue() == committee.committeeIndex)
                                        .orElse(true))
                            .flatMap(committee -> committee.getAllCandidates().stream())
                            .forEach(
                                candidate ->
                                    attestations.add(
                                        candidate.toAttestation(
                                            getAttestationSchema(candidate))))));
    return attestations;
  }

  /** Records the attesters a block included, so that later blocks prefer new ones. */
  @Override
  public synchronized void onAttestationsIncludedInBlock(
      final UInt64 slot, final Iterable<Attestation> attestations) {
    for (final Attestation attestation : attestations) {
      if (!(attestation instanceof AttestationPq aggregate)) {
        continue;
      }
      final Map<Integer, CommitteeAttestations> committees =
          committeesByDataRoot.get(aggregate.getData().hashTreeRoot());
      if (committees == null) {
        continue;
      }
      final SszBitlist bits = aggregate.getAggregationBits();
      int offset = 0;
      for (final UInt64 committeeIndex : aggregate.getCommitteeIndicesRequired()) {
        final CommitteeAttestations committee = committees.get(committeeIndex.intValue());
        if (committee == null) {
          // Its size is unknown, so the later committees' bits can't be found
          break;
        }
        for (int i = 0; i < committee.committeeSize; i++) {
          if (offset + i < bits.size() && bits.getBit(offset + i)) {
            committee.included.set(i);
          }
        }
        offset += committee.committeeSize;
      }
    }
  }

  /** The included attesters may have been on the abandoned branch, so they are forgotten. */
  @Override
  public synchronized void onReorg(final UInt64 commonAncestorSlot) {
    committeesByDataRoot
        .values()
        .forEach(committees -> committees.values().forEach(c -> c.included.clear()));
  }

  @Override
  public void onSlot(final UInt64 slot) {
    pruneExpired(slot);
    mergedProofs.prune(slot);
    if (asyncRunner.isEmpty()) {
      return;
    }
    final AsyncRunner runner = asyncRunner.get();
    noteProposalDuty(slot.increment());
    if (isPq(slot) && hasLocalAggregationDuties(slot)) {
      scheduleAggregatePreparation(runner, slot);
    }
    if (starkProver.isIncrementallyMergeable()) {
      runner.runAsync(() -> prepareBlockProof(slot.increment())).finishError(LOG);
    }
  }

  /** Records this node's duty to propose the block at {@code blockSlot}, for the PQ telemetry. */
  private void noteProposalDuty(final UInt64 blockSlot) {
    if (!PqMeasurement.isEnabled() || !isPq(blockSlot)) {
      return;
    }
    recentChainData
        .isBlockProposerConnected(blockSlot)
        .thenAccept(
            isProposing -> {
              if (isProposing) {
                PqDuties.proposalKnown(
                    blockSlot, TimeUnit.MILLISECONDS.toNanos(slotStartMillis(blockSlot)));
              }
            })
        .finishError(LOG);
  }

  private synchronized boolean hasLocalAggregationDuties(final UInt64 slot) {
    return localAggregationDuties.containsKey(slot);
  }

  private boolean isPq(final UInt64 slot) {
    return spec.atSlot(slot).getMilestone().isGreaterThanOrEqualTo(SpecMilestone.PQ);
  }

  /** The first aggregator's collection cutoff, get_aggregation_cutoff_ms(0). */
  private long aggregationCutoffMillis(final UInt64 slot) {
    return spec.getAggregationCutoffMillis(slot, 0);
  }

  private long slotStartMillis(final UInt64 slot) {
    return spec.computeTimeMillisAtSlot(slot, recentChainData.getGenesisTimeMillis()).longValue();
  }

  /** The time from now until {@code offsetMillis} into {@code slot}, or none once it's passed. */
  private Duration untilSlotOffset(final UInt64 slot, final long offsetMillis) {
    return Duration.ofMillis(
        Math.max(
            0, slotStartMillis(slot) + offsetMillis - timeProvider.getTimeInMillis().longValue()));
  }

  private synchronized void pruneExpired(final UInt64 slot) {
    localAggregationDuties.headMap(slot, false).clear();
    // An aggregate is due in its slot; the slot before is kept for an aggregator running late
    preparedAggregates.headMap(slot.minusMinZero(1), false).clear();
    if (slot.isLessThan(ATTESTATION_RETENTION_SLOTS)) {
      return;
    }
    final NavigableMap<UInt64, Set<Bytes32>> expired =
        dataRootsBySlot.headMap(slot.minus(ATTESTATION_RETENTION_SLOTS), false);
    expired
        .values()
        .forEach(
            roots ->
                roots.forEach(
                    root -> {
                      final Map<Integer, CommitteeAttestations> committees =
                          committeesByDataRoot.remove(root);
                      if (committees != null) {
                        committees.values().forEach(committee -> size -= committee.size());
                      }
                    }));
    expired.clear();
  }

  /**
   * @param message a network aggregate's gossip message, while measuring, for the proposal duties
   *     that reuse its proof
   */
  private record ProvenAggregate(
      SszBitlist bits, Bytes proof, Optional<Map<String, Object>> message) {}

  /** A single attestation's XMSS signature and the validator who made it. */
  private record SingleSignature(int attesterIndex, Bytes signature) {}

  record SelectedData(AttestationData data, List<SelectedCommittee> committees) {}

  /**
   * @param merged the committee proofs merged, into an earlier merged proof or not
   * @param round how many merges built the proof, 0 when there was nothing to merge
   * @param leftOut the committees a merge left out to stay within {@link #maxProofsPerMerge}, which
   *     a later merge can add; 0 when nothing new was merged
   */
  private record MergeResult(
      List<SelectedData> included,
      Bytes proof,
      int merged,
      int round,
      int leftOut,
      Optional<String> operationId) {}

  /** A proof and the backend call that made it, a no-op one when there was none. */
  private record Proof(Bytes bytes, PqMeasurement.Operation operation) {

    /** The proof of {@code committee} is installed for its consumer, {@code readyKind}. */
    void ready(final String readyKind, final SelectedCommittee committee) {
      operation.ready(
          readyKind,
          Optional.of(PqMeasurement.Claims.outputOnly(committee.claims().size())),
          false);
    }
  }

  /** A merged proof and the backend call that merged it, a no-op one when there was none. */
  private record Merged(Bytes proof, PqMeasurement.Operation operation) {}

  private record PreparedKey(Bytes32 dataRoot, int committeeIndex) {}

  /** An aggregate being proven at the collection cutoff, of the attesters at {@code bits}. */
  private record PreparedAggregate(BitSet bits, SafeFuture<PqAggregate> aggregate) {}

  /**
   * A committee's attesters chosen for a block or an aggregate, with what proves them: a network
   * aggregate's proof, or the single attestations' signatures to prove.
   */
  record SelectedCommittee(
      CommitteeAttestations source,
      int committeeIndex,
      int committeeSize,
      int committeesPerSlot,
      BitSet bits,
      XmssAggregateStatement statement,
      Set<Claim> claims,
      Optional<Bytes> networkProof,
      Optional<Map<String, Object>> networkMessage,
      List<Bytes> signatures) {}

  private record DataCandidate(
      AttestationData data,
      boolean isTimely,
      int newAttesterCount,
      List<CommitteeCandidate> committees) {}

  /**
   * One committee's attesters for an attestation: a network aggregate with its proof, or the single
   * attestations, whose proof is built when needed.
   */
  private final class CommitteeCandidate {
    private final CommitteeAttestations committee;
    private final BitSet bits;
    private final Optional<Bytes> networkProof;
    private final Optional<Map<String, Object>> networkMessage;
    private final int newAttesterCount;

    private CommitteeCandidate(
        final CommitteeAttestations committee,
        final BitSet bits,
        final Optional<Bytes> networkProof,
        final Optional<Map<String, Object>> networkMessage) {
      this.committee = committee;
      this.bits = bits;
      this.networkProof = networkProof;
      this.networkMessage = networkMessage;
      final BitSet newBits = (BitSet) bits.clone();
      newBits.andNot(committee.included);
      this.newAttesterCount = newBits.cardinality();
    }

    CommitteeAttestations committee() {
      return committee;
    }

    int attesterCount() {
      return bits.cardinality();
    }

    int newAttesterCount() {
      return newAttesterCount;
    }

    long proofSize() {
      return networkProof
          .map(proof -> (long) proof.size())
          .orElseGet(() -> starkProver.proofSizeOf(attesterCount()));
    }

    /** What proving and merging this candidate needs, taken while holding the pool's lock. */
    SelectedCommittee select(final BeaconState state) {
      final List<Bytes> signatures = new ArrayList<>();
      if (networkProof.isEmpty()) {
        bits.stream()
            .forEach(
                position -> signatures.add(committee.singleSignatures.get(position).signature()));
      }
      final XmssAggregateStatement statement = statement(state);
      return new SelectedCommittee(
          committee,
          committee.committeeIndex,
          committee.committeeSize,
          PqMeasurement.isEnabled() ? committeesPerSlot(state, committee.data.getSlot()) : 0,
          bits,
          statement,
          Claim.of(statement),
          networkProof,
          networkMessage,
          signatures);
    }

    /**
     * The committees per slot at {@code slot}, for the PQ measurement export; from the state's
     * epoch when it's too far behind to tell.
     */
    private int committeesPerSlot(final BeaconState state, final UInt64 slot) {
      try {
        return spec.getCommitteeCountPerSlot(state, spec.computeEpochAtSlot(slot)).intValue();
      } catch (final IllegalArgumentException e) {
        return spec.getCommitteeCountPerSlot(state, spec.getCurrentEpoch(state)).intValue();
      }
    }

    /**
     * The statement this candidate's proof proves. Built from the single attestations' attesters,
     * it needs no committee lookup, so the state may be well behind the attestation, e.g. after
     * empty slots. A network aggregate's needs its committee from {@code state}, which must be
     * recent enough, as a block's state is.
     */
    XmssAggregateStatement statement(final BeaconState state) {
      final BeaconStateAccessorsPq accessors =
          (BeaconStateAccessorsPq) spec.atSlot(state.getSlot()).beaconStateAccessors();
      if (networkProof.isPresent()) {
        return accessors
            .getAttestationStatements(state, toAttestation(getAttestationSchema(this)))
            .getFirst();
      }
      final IntList attesters = new IntArrayList(bits.cardinality());
      bits.stream()
          .forEach(
              position -> attesters.add(committee.singleSignatures.get(position).attesterIndex()));
      return accessors.getAttestationStatement(state, committee.data, attesters);
    }

    AttestationPq toAttestation(final AttestationPqSchema schema) {
      return schema.create(
          schema
              .getAggregationBitsSchema()
              .ofBits(committee.committeeSize, bits.stream().toArray()),
          committee.data,
          schema.getCommitteeBitsSchema().orElseThrow().ofBits(committee.committeeIndex));
    }
  }

  private final class CommitteeAttestations {
    private final AttestationData data;
    private final int committeeIndex;
    private final int committeeSize;
    private final Bytes32 shufflingSeed;
    // By position in the committee
    private final Int2ObjectSortedMap<SingleSignature> singleSignatures =
        new Int2ObjectAVLTreeMap<>();
    private final List<ProvenAggregate> aggregates = new ArrayList<>();
    private final BitSet included = new BitSet();

    private CommitteeAttestations(
        final AttestationData data,
        final int committeeIndex,
        final int committeeSize,
        final Bytes32 shufflingSeed) {
      this.data = data;
      this.committeeIndex = committeeIndex;
      this.committeeSize = committeeSize;
      this.shufflingSeed = shufflingSeed;
    }

    int size() {
      return singleSignatures.size() + aggregates.size();
    }

    SszBitlist toAggregationBits(final BitSet bits) {
      return SchemaDefinitionsPq.required(spec.atSlot(data.getSlot()).getSchemaDefinitions())
          .getPqAttestationSchemas()
          .getAttestationSchema()
          .getAggregationBitsSchema()
          .ofBits(committeeSize, bits.stream().toArray());
    }

    /** Adds an aggregate unless one already kept covers it, and returns the change in size. */
    int addAggregate(final ProvenAggregate aggregate) {
      if (aggregates.stream().anyMatch(kept -> kept.bits().isSuperSetOf(aggregate.bits()))) {
        return 0;
      }
      final int before = aggregates.size();
      aggregates.removeIf(kept -> aggregate.bits().isSuperSetOf(kept.bits()));
      aggregates.add(aggregate);
      if (aggregates.size() > MAX_AGGREGATES_PER_COMMITTEE) {
        aggregates.sort(Comparator.comparingInt(kept -> -kept.bits().getBitCount()));
        aggregates.subList(MAX_AGGREGATES_PER_COMMITTEE, aggregates.size()).clear();
      }
      return aggregates.size() - before;
    }

    /** The single attestations as a candidate to prove, if there are any. */
    Optional<CommitteeCandidate> getSinglesCandidate() {
      if (singleSignatures.isEmpty()) {
        return Optional.empty();
      }
      final BitSet bits = new BitSet(committeeSize);
      singleSignatures.keySet().forEach(bits::set);
      return Optional.of(new CommitteeCandidate(this, bits, Optional.empty(), Optional.empty()));
    }

    /**
     * Whether a network aggregate kept includes all the {@code attesters}, which makes an aggregate
     * of them redundant (should_broadcast_aggregate, is_non_strict_superset).
     */
    boolean hasAggregateCovering(final BitSet attesters) {
      return aggregates.stream()
          .anyMatch(
              aggregate ->
                  attesters.stream().allMatch(position -> aggregate.bits().isSet(position)));
    }

    List<CommitteeCandidate> getAllCandidates() {
      final List<CommitteeCandidate> candidates = new ArrayList<>();
      getSinglesCandidate().ifPresent(candidates::add);
      for (final ProvenAggregate aggregate : aggregates) {
        final BitSet bits = new BitSet(committeeSize);
        aggregate.bits().streamAllSetBits().forEach(bits::set);
        candidates.add(
            new CommitteeCandidate(
                this, bits, Optional.of(aggregate.proof()), aggregate.message()));
      }
      return candidates;
    }

    Optional<CommitteeCandidate> getBestCandidate(final boolean newAttestersOnly) {
      return getBestCandidate(newAttestersOnly, false);
    }

    /**
     * The candidate with the most attesters, or the most not yet on chain, of those with a proof
     * already if {@code provenOnly}. A network aggregate wins a tie, as its proof is already built.
     */
    Optional<CommitteeCandidate> getBestCandidate(
        final boolean newAttestersOnly, final boolean provenOnly) {
      return getAllCandidates().stream()
          .filter(candidate -> !newAttestersOnly || candidate.newAttesterCount() > 0)
          .filter(candidate -> !provenOnly || candidate.networkProof.isPresent())
          .max(
              Comparator.comparingInt(
                      (CommitteeCandidate candidate) ->
                          newAttestersOnly
                              ? candidate.newAttesterCount()
                              : candidate.attesterCount())
                  .thenComparing(candidate -> candidate.networkProof.isPresent()));
    }
  }
}
