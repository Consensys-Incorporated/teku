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

package tech.pegasys.teku.spec.util;

import static com.google.common.base.Preconditions.checkNotNull;

import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.SszVector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64List;
import tech.pegasys.teku.infrastructure.ssz.collections.SszUInt64Vector;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszByte;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSet;

/**
 * Random PQ states: Gloas's fields without the eth1 fields, sync committees and deposit request
 * start index, and with PQ's preregistrations, attesting sets and core entry balance. Unless set,
 * every validator is in the core of the previous, current and next epochs of the state's slot.
 */
public class BeaconStateBuilderPq
    extends AbstractBeaconStateBuilder<BeaconStatePq, MutableBeaconStatePq, BeaconStateBuilderPq> {
  private UInt64 nextWithdrawalIndex;
  private UInt64 nextWithdrawalValidatorIndex;

  private SszList<SszByte> previousEpochParticipation;
  private SszList<SszByte> currentEpochParticipation;
  private SszUInt64List inactivityScores;

  private SszUInt64Vector proposerLookahead;

  private ExecutionPayloadBid latestExecutionPayloadBid;
  private SszList<Builder> builders;
  private UInt64 nextWithdrawalBuilderIndex;
  private SszBitvector executionPayloadAvailability;
  private Bytes32 latestBlockHash;

  private Optional<SszVector<AttestingSet>> attestingSets = Optional.empty();
  private UInt64 coreEntryBalance;

  protected BeaconStateBuilderPq(
      final SpecVersion spec,
      final DataStructureUtil dataStructureUtil,
      final int defaultValidatorCount,
      final int defaultBuilderCount,
      final int defaultItemsInSSZLists) {
    super(
        spec,
        dataStructureUtil,
        defaultValidatorCount,
        defaultBuilderCount,
        defaultItemsInSSZLists);
  }

  public static BeaconStateBuilderPq create(
      final DataStructureUtil dataStructureUtil,
      final Spec spec,
      final int defaultValidatorCount,
      final int defaultBuilderCount,
      final int defaultItemsInSSZLists) {
    return new BeaconStateBuilderPq(
        spec.forMilestone(SpecMilestone.IZAR),
        dataStructureUtil,
        defaultValidatorCount,
        defaultBuilderCount,
        defaultItemsInSSZLists);
  }

  @Override
  protected BeaconStatePq getEmptyState() {
    return BeaconStatePq.required(getBeaconStateSchema().createEmpty());
  }

  @Override
  protected void setUniqueFields(final MutableBeaconStatePq state) {
    state.setPreviousEpochParticipation(previousEpochParticipation);
    state.setCurrentEpochParticipation(currentEpochParticipation);
    state.setInactivityScores(inactivityScores);
    state.setLatestExecutionPayloadBid(latestExecutionPayloadBid);
    state.setNextWithdrawalIndex(nextWithdrawalIndex);
    state.setNextWithdrawalValidatorIndex(nextWithdrawalValidatorIndex);
    state.setProposerLookahead(proposerLookahead);
    state.setBuilders(builders);
    state.setNextWithdrawalBuilderIndex(nextWithdrawalBuilderIndex);
    state.setExecutionPayloadAvailability(executionPayloadAvailability);
    state.setLatestBlockHash(latestBlockHash);
    state.setAttestingSets(attestingSets.orElseGet(() -> everyValidatorInTheCore(state)));
    state.setCoreEntryBalance(coreEntryBalance);
  }

  public BeaconStateBuilderPq attestingSets(final SszVector<AttestingSet> attestingSets) {
    checkNotNull(attestingSets);
    this.attestingSets = Optional.of(attestingSets);
    return this;
  }

  public BeaconStateBuilderPq coreEntryBalance(final UInt64 coreEntryBalance) {
    checkNotNull(coreEntryBalance);
    this.coreEntryBalance = coreEntryBalance;
    return this;
  }

  public BeaconStateBuilderPq latestExecutionPayloadBid(
      final ExecutionPayloadBid latestExecutionPayloadBid) {
    checkNotNull(latestExecutionPayloadBid);
    this.latestExecutionPayloadBid = latestExecutionPayloadBid;
    return this;
  }

  public BeaconStateBuilderPq builders(final SszList<Builder> builders) {
    checkNotNull(builders);
    this.builders = builders;
    return this;
  }

  public BeaconStateBuilderPq latestBlockHash(final Bytes32 latestBlockHash) {
    checkNotNull(latestBlockHash);
    this.latestBlockHash = latestBlockHash;
    return this;
  }

  public BeaconStateBuilderPq proposerLookahead(final SszUInt64Vector proposerLookahead) {
    checkNotNull(proposerLookahead);
    this.proposerLookahead = proposerLookahead;
    return this;
  }

  private SszVector<AttestingSet> everyValidatorInTheCore(final BeaconStatePq state) {
    final BeaconStateSchemaPq schema = getBeaconStateSchema();
    final int attestingSetEpochs = schema.getAttestingSetsSchema().getLength();
    final List<UInt64> core =
        LongStream.range(0, state.getValidators().size()).mapToObj(UInt64::valueOf).toList();
    final UInt64 currentEpoch = spec.miscHelpers().computeEpochAtSlot(state.getSlot());
    final AttestingSet[] sets = new AttestingSet[attestingSetEpochs];
    for (int offset = -1; offset <= 1; offset++) {
      final UInt64 epoch = offset < 0 ? currentEpoch.minusMinZero(1) : currentEpoch.plus(offset);
      sets[epoch.mod(attestingSetEpochs).intValue()] =
          schema
              .getAttestingSetsSchema()
              .getAttestingSetSchema()
              .create(epoch, core, List.of(), UInt64.ZERO);
    }
    for (int i = 0; i < sets.length; i++) {
      if (sets[i] == null) {
        sets[i] = schema.getAttestingSetsSchema().getAttestingSetSchema().getDefault();
      }
    }
    return schema.getAttestingSetsSchema().of(sets);
  }

  private BeaconStateSchemaPq getBeaconStateSchema() {
    return BeaconStateSchemaPq.required(spec.getSchemaDefinitions().getBeaconStateSchema());
  }

  @Override
  protected void initDefaults() {
    super.initDefaults();

    final BeaconStateSchemaPq schema = getBeaconStateSchema();

    previousEpochParticipation =
        dataStructureUtil.randomSszList(
            schema.getPreviousEpochParticipationSchema(),
            defaultValidatorCount,
            dataStructureUtil::randomSszByte);
    currentEpochParticipation =
        dataStructureUtil.randomSszList(
            schema.getCurrentEpochParticipationSchema(),
            defaultValidatorCount,
            dataStructureUtil::randomSszByte);
    inactivityScores =
        dataStructureUtil.randomSszUInt64List(
            schema.getInactivityScoresSchema(), defaultValidatorCount);

    nextWithdrawalIndex = UInt64.ZERO;
    nextWithdrawalValidatorIndex =
        defaultValidatorCount > 0
            ? dataStructureUtil.randomUInt64(defaultValidatorCount)
            : UInt64.ZERO;

    proposerLookahead =
        dataStructureUtil.randomSszUInt64Vector(
            schema.getProposerLookaheadSchema(),
            schema.getProposerLookaheadSchema().getMaxLength(),
            () ->
                defaultValidatorCount > 0
                    ? dataStructureUtil.randomUInt64(defaultValidatorCount)
                    : UInt64.ZERO);

    latestExecutionPayloadBid = dataStructureUtil.randomExecutionPayloadBid();
    builders =
        dataStructureUtil.randomSszList(
            schema.getBuildersSchema(), defaultBuilderCount, dataStructureUtil::randomBuilder);
    nextWithdrawalBuilderIndex =
        defaultBuilderCount > 0 ? dataStructureUtil.randomUInt64(defaultBuilderCount) : UInt64.ZERO;
    executionPayloadAvailability =
        dataStructureUtil.randomSszBitvector(
            (int) schema.getExecutionPayloadAvailabilitySchema().getMaxLength());
    latestBlockHash = Bytes32.ZERO;
    coreEntryBalance = UInt64.ZERO;
  }
}
