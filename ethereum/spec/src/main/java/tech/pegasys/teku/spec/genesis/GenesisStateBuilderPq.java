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

package tech.pegasys.teku.spec.genesis;

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;
import static tech.pegasys.teku.spec.config.SpecConfig.GENESIS_EPOCH;
import static tech.pegasys.teku.spec.constants.PqConstants.PQ_VALIDATOR_VERSION;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszByte;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.constants.WithdrawalPrefixes;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateSchemaGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.MutableBeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.Builder;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.logic.versions.fulu.helpers.BeaconStateAccessorsFulu;
import tech.pegasys.teku.spec.logic.versions.fulu.helpers.MiscHelpersFulu;
import tech.pegasys.teku.spec.logic.versions.gloas.helpers.BeaconStateAccessorsGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch.AttestingSets;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Builds a PQ beacon state at genesis from validators and builders given by their keys.
 *
 * <p>The PQ spec has no genesis from deposits, so this follows consensus-specs' test helper
 * create_genesis_state for PQ:
 *
 * <ul>
 *   <li>a validator whose effective balance reaches MIN_ACTIVATION_BALANCE is active at genesis;
 *   <li>the attesting sets of epochs 0 and 1 are those of an upgrade at genesis
 *       (initialize_attesting_sets): a core of the top CORE_SIZE active validators by core rank,
 *       and an orbit drawn from the rest;
 *   <li>the genesis bid names the execution genesis block as its parent and commits to no payload
 *       of its own, so the genesis block is EMPTY, as in Gloas;
 *   <li>every RANDAO mix starts as {@link #randaoMix(Bytes32)}, the execution genesis block hash
 *       unless set.
 * </ul>
 *
 * <p>The effective balance is capped by the validator's {@code max_effective_balance}.
 */
public class GenesisStateBuilderPq {

  private final SpecVersion specVersion;
  private final SpecConfigPq config;
  private final SchemaDefinitionsPq schemaDefinitions;
  private final MiscHelpersPq miscHelpers;
  private final AttestingSets attestingSets;
  private final List<ValidatorPq> validators = new ArrayList<>();
  private final List<UInt64> balances = new ArrayList<>();
  private final List<Builder> builders = new ArrayList<>();

  private Fork fork;
  private UInt64 genesisTime = UInt64.ZERO;
  private Bytes32 executionBlockHash = Bytes32.ZERO;
  private Optional<Bytes32> randaoMix = Optional.empty();
  private UInt64 gasLimit = UInt64.ZERO;

  public GenesisStateBuilderPq(final Spec spec) {
    checkArgument(
        spec.getGenesisSpec().getMilestone() == SpecMilestone.IZAR,
        "A PQ genesis needs PQ at genesis, not %s",
        spec.getGenesisSpec().getMilestone());
    this.specVersion = spec.getGenesisSpec();
    this.config = SpecConfigPq.required(specVersion.getConfig());
    this.schemaDefinitions = SchemaDefinitionsPq.required(specVersion.getSchemaDefinitions());
    this.miscHelpers = MiscHelpersPq.required(specVersion.miscHelpers());
    this.attestingSets =
        new AttestingSets(
            config,
            miscHelpers,
            BeaconStateAccessorsPq.required(specVersion.beaconStateAccessors()),
            schemaDefinitions);
    this.fork = spec.getForkSchedule().getGenesisFork();
  }

  /** The genesis fork; the fork schedule's genesis fork unless set. */
  public GenesisStateBuilderPq fork(final Fork fork) {
    this.fork = fork;
    return this;
  }

  public GenesisStateBuilderPq genesisTime(final UInt64 genesisTime) {
    this.genesisTime = genesisTime;
    return this;
  }

  /** The hash of the execution genesis block, which the genesis bid builds on. */
  public GenesisStateBuilderPq executionBlockHash(final Bytes32 executionBlockHash) {
    this.executionBlockHash = executionBlockHash;
    return this;
  }

  /** The gas limit of the execution genesis block, which the genesis bid carries. */
  public GenesisStateBuilderPq gasLimit(final UInt64 gasLimit) {
    this.gasLimit = gasLimit;
    return this;
  }

  /** The value of every RANDAO mix at genesis; the execution genesis block hash unless set. */
  public GenesisStateBuilderPq randaoMix(final Bytes32 randaoMix) {
    this.randaoMix = Optional.of(randaoMix);
    return this;
  }

  /**
   * A validator with this execution address and sweep threshold, active at genesis if its effective
   * balance reaches MIN_ACTIVATION_BALANCE.
   */
  public GenesisStateBuilderPq addValidator(
      final XmssPublicKey pubkey,
      final Bytes vrfRoot,
      final Eth1Address executionAddress,
      final UInt64 maxEffectiveBalance,
      final UInt64 balance) {
    final UInt64 effectiveBalance =
        balance.minus(balance.mod(config.getEffectiveBalanceIncrement())).min(maxEffectiveBalance);
    final UInt64 activationEpoch =
        effectiveBalance.isGreaterThanOrEqualTo(config.getMinActivationBalance())
            ? GENESIS_EPOCH
            : FAR_FUTURE_EPOCH;
    validators.add(
        new ValidatorPq(
            PQ_VALIDATOR_VERSION,
            pubkey,
            vrfRoot,
            executionAddress,
            maxEffectiveBalance,
            effectiveBalance,
            false,
            activationEpoch,
            activationEpoch,
            FAR_FUTURE_EPOCH,
            FAR_FUTURE_EPOCH));
    balances.add(balance);
    return this;
  }

  /**
   * A validator as get_validator_from_deposit makes it from {@code withdrawalCredentials}. BLS
   * credentials, of which Izar makes no validator, give no execution address and a
   * MIN_ACTIVATION_BALANCE threshold, as in eth-beacon-genesis.
   */
  public GenesisStateBuilderPq addValidatorWithCredentials(
      final XmssPublicKey pubkey,
      final Bytes vrfRoot,
      final Bytes32 withdrawalCredentials,
      final UInt64 balance) {
    if (withdrawalCredentials.get(0) == WithdrawalPrefixes.BLS_WITHDRAWAL_BYTE) {
      return addValidator(
          pubkey, vrfRoot, Eth1Address.ZERO, config.getMinActivationBalance(), balance);
    }
    final ValidatorPq fromDeposit =
        miscHelpers.getValidatorFromDeposit(pubkey, vrfRoot, withdrawalCredentials, balance);
    return addValidator(
        pubkey,
        vrfRoot,
        fromDeposit.getExecutionAddress(),
        fromDeposit.getMaxEffectiveBalance(),
        balance);
  }

  public GenesisStateBuilderPq addBuilder(
      final XmssPublicKey pubkey, final Eth1Address executionAddress, final UInt64 balance) {
    builders.add(
        new BuilderPq(pubkey, 0, executionAddress, balance, GENESIS_EPOCH, FAR_FUTURE_EPOCH));
    return this;
  }

  public BeaconState build() {
    final MutableBeaconStatePq state =
        MutableBeaconStatePq.required(schemaDefinitions.getBeaconStateSchema().createBuilder());
    state.setGenesisTime(genesisTime);
    state.setFork(fork);
    final Bytes32 mix = randaoMix.orElse(executionBlockHash);
    for (int i = 0; i < state.getRandaoMixes().size(); i++) {
      state.getRandaoMixes().setElement(i, mix);
    }

    for (int i = 0; i < validators.size(); i++) {
      state.getValidators().append(validators.get(i));
      state.getBalances().appendElement(balances.get(i));
      state.getPreviousEpochParticipation().append(SszByte.ZERO);
      state.getCurrentEpochParticipation().append(SszByte.ZERO);
      state.getInactivityScores().append(SszUInt64.ZERO);
    }
    // The attesting sets of the first two epochs are those of an upgrade at genesis
    attestingSets.initializeAttestingSets(state);
    state.setGenesisValidatorsRoot(state.getValidators().hashTreeRoot());

    state.setLatestBlockHash(executionBlockHash);
    state.setLatestExecutionPayloadBid(
        schemaDefinitions
            .getExecutionPayloadBidSchema()
            .create(
                executionBlockHash,
                Bytes32.ZERO,
                Bytes32.ZERO,
                Bytes32.ZERO,
                Bytes20.ZERO,
                gasLimit,
                UInt64.ZERO,
                UInt64.ZERO,
                UInt64.ZERO,
                UInt64.ZERO,
                schemaDefinitions.getBlobKzgCommitmentsSchema().of(),
                schemaDefinitions.getExecutionRequestsSchema().getDefault().hashTreeRoot()));
    // The genesis body embeds the bid
    state.setLatestBlockHeader(
        new BeaconBlockHeader(
            SpecConfig.GENESIS_SLOT,
            UInt64.ZERO,
            Bytes32.ZERO,
            Bytes32.ZERO,
            schemaDefinitions.getBeaconBlockBodySchema().createGenesisBody(state).hashTreeRoot()));

    state.setBuilders(
        BeaconStateSchemaGloas.required(state.getBeaconStateSchema())
            .getBuildersSchema()
            .createFromElements(builders));
    state.setExecutionPayloadAvailability(
        schemaDefinitions
            .getExecutionPayloadAvailabilitySchema()
            .ofBits(IntStream.range(0, config.getSlotsPerHistoricalRoot()).toArray()));
    state.setPtcWindow(
        BeaconStateAccessorsGloas.required(specVersion.beaconStateAccessors())
            .initializePtcWindow(state));
    state.setProposerLookahead(
        schemaDefinitions
            .getProposerLookaheadSchema()
            .of(
                MiscHelpersFulu.required(specVersion.miscHelpers())
                    .initializeProposerLookahead(
                        state,
                        BeaconStateAccessorsFulu.required(specVersion.beaconStateAccessors()))));
    return state.commitChanges();
  }
}
