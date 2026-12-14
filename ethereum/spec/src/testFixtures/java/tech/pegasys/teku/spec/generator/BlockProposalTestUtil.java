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

package tech.pegasys.teku.spec.generator;

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.spec.config.SpecConfigGloas.BUILDER_INDEX_SELF_BUILD;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.ssz.SSZ;
import org.apache.tuweni.units.bigints.UInt256;
import org.hyperledger.besu.ethereum.rlp.BytesValueRLPOutput;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.ethereum.performance.trackers.BlockProductionPerformance;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.kzg.KZGCommitment;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.datastructures.blobs.BlobKzgCommitmentsSchema;
import tech.pegasys.teku.spec.datastructures.blobs.versions.deneb.Blob;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.blocks.Eth1Data;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBodyBuilder;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.altair.SyncAggregate;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.capella.BeaconBlockBodySchemaCapella;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyBuilderPq;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.VrfProofSchema;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestation;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.SignedExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayload;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadBlockHashCalculator;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadHeader;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadSchema;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionRequests;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.Deposit;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.operations.SignedBlsToExecutionChange;
import tech.pegasys.teku.spec.datastructures.operations.SignedVoluntaryExit;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.bellatrix.BeaconStateBellatrix;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.type.SszKZGCommitment;
import tech.pegasys.teku.spec.datastructures.util.BeaconBlockBodyLists;
import tech.pegasys.teku.spec.datastructures.util.BlobsUtil;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.EpochProcessingException;
import tech.pegasys.teku.spec.logic.common.statetransition.exceptions.SlotProcessingException;
import tech.pegasys.teku.spec.logic.common.util.ExecutionPayloadProposalUtil.ExecutionPayloadProposalData;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsBellatrix;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsDeneb;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.spec.util.pq.PqTestVrfTrees;
import tech.pegasys.teku.xmss.XmssSignature;

public class BlockProposalTestUtil {

  private final Spec spec;
  private final DataStructureUtil dataStructureUtil;
  private final SigningRootUtil signingRootUtil;
  private final Bytes emptyBlockAccessList;

  // used for ePBS to cache the data required for proposing the execution payload by the builder
  private final Map<UInt64, ExecutionPayloadProposalData> executionPayloadProposalDataCache =
      new HashMap<>();

  public BlockProposalTestUtil(final Spec spec) {
    this.spec = spec;
    this.dataStructureUtil = new DataStructureUtil(spec);
    this.signingRootUtil = new SigningRootUtil(spec);
    this.emptyBlockAccessList = createEmptyBlockAccessList();
  }

  public SafeFuture<SignedBlockAndState> createBlock(
      final Signer signer,
      final UInt64 newSlot,
      final BeaconState previousState,
      final Bytes32 parentBlockSigningRoot,
      final Optional<SszList<Attestation>> attestations,
      final Optional<SszList<Deposit>> deposits,
      final Optional<SszList<AttesterSlashing>> attesterSlashings,
      final Optional<SszList<ProposerSlashing>> proposerSlashings,
      final Optional<SszList<SignedVoluntaryExit>> exits,
      final Optional<Eth1Data> eth1Data,
      final Optional<List<Bytes>> transactions,
      final Optional<Bytes32> terminalBlock,
      final Optional<ExecutionPayload> executionPayload,
      final Optional<SyncAggregate> syncAggregate,
      final Optional<SszList<SignedBlsToExecutionChange>> blsToExecutionChanges,
      final Optional<SszList<SszKZGCommitment>> kzgCommitments,
      final Optional<SszList<PayloadAttestation>> payloadAttestations,
      final Optional<ExecutionRequests> parentExecutionRequests,
      final boolean buildOnEmptyParent,
      final boolean skipStateTransition)
      throws EpochProcessingException, SlotProcessingException {
    final BeaconBlockBodyLists blockBodyLists = BeaconBlockBodyLists.ofSpecAtSlot(spec, newSlot);
    if (skipStateTransition) {
      return createNewBlockSkippingStateTransition(
          signer,
          newSlot,
          previousState,
          parentBlockSigningRoot,
          eth1Data,
          attestations.orElse(blockBodyLists.createAttestations()),
          proposerSlashings.orElse(blockBodyLists.createProposerSlashings()),
          attesterSlashings.orElse(blockBodyLists.createAttesterSlashings()),
          deposits,
          exits,
          transactions,
          terminalBlock,
          executionPayload,
          blsToExecutionChanges,
          kzgCommitments,
          payloadAttestations,
          parentExecutionRequests,
          buildOnEmptyParent);
    }
    return createNewBlock(
        signer,
        newSlot,
        previousState,
        parentBlockSigningRoot,
        eth1Data,
        attestations.orElse(blockBodyLists.createAttestations()),
        proposerSlashings.orElse(blockBodyLists.createProposerSlashings()),
        attesterSlashings.orElse(blockBodyLists.createAttesterSlashings()),
        deposits,
        exits,
        transactions,
        terminalBlock,
        executionPayload,
        syncAggregate,
        blsToExecutionChanges,
        kzgCommitments,
        payloadAttestations,
        parentExecutionRequests,
        buildOnEmptyParent);
  }

  public SafeFuture<SignedBlockAndState> createBlockWithBlobs(
      final Signer signer,
      final UInt64 newSlot,
      final BeaconState previousState,
      final Bytes32 parentBlockSigningRoot,
      final Optional<SszList<Attestation>> attestations,
      final Optional<SszList<Deposit>> deposits,
      final Optional<SszList<AttesterSlashing>> attesterSlashings,
      final Optional<SszList<ProposerSlashing>> proposerSlashings,
      final Optional<SszList<SignedVoluntaryExit>> exits,
      final Optional<Eth1Data> eth1Data,
      final Optional<List<Bytes>> transactions,
      final Optional<Bytes32> terminalBlock,
      final Optional<ExecutionPayload> executionPayload,
      final Optional<SyncAggregate> syncAggregate,
      final Optional<SszList<SignedBlsToExecutionChange>> blsToExecutionChanges,
      final BlobsUtil blobsUtil,
      final List<Blob> blobs,
      final Optional<SszList<PayloadAttestation>> payloadAttestations,
      final Optional<ExecutionRequests> parentExecutionRequests,
      final boolean buildOnEmptyParent,
      final boolean skipStateTransition)
      throws EpochProcessingException, SlotProcessingException {
    final BeaconBlockBodyLists blockBodyLists = BeaconBlockBodyLists.ofSpecAtSlot(spec, newSlot);
    final List<KZGCommitment> generatedBlobKzgCommitments = blobsUtil.blobsToKzgCommitments(blobs);

    final BlobKzgCommitmentsSchema blobKzgCommitmentsSchema =
        SchemaDefinitionsDeneb.required(spec.atSlot(newSlot).getSchemaDefinitions())
            .getBlobKzgCommitmentsSchema();

    final SszList<SszKZGCommitment> kzgCommitments =
        generatedBlobKzgCommitments.stream()
            .map(SszKZGCommitment::new)
            .collect(blobKzgCommitmentsSchema.collector());

    if (skipStateTransition) {
      return createNewBlockSkippingStateTransition(
          signer,
          newSlot,
          previousState,
          parentBlockSigningRoot,
          eth1Data,
          attestations.orElse(blockBodyLists.createAttestations()),
          proposerSlashings.orElse(blockBodyLists.createProposerSlashings()),
          attesterSlashings.orElse(blockBodyLists.createAttesterSlashings()),
          deposits,
          exits,
          transactions,
          terminalBlock,
          executionPayload,
          blsToExecutionChanges,
          Optional.of(kzgCommitments),
          payloadAttestations,
          parentExecutionRequests,
          buildOnEmptyParent);
    } else {
      return createNewBlock(
          signer,
          newSlot,
          previousState,
          parentBlockSigningRoot,
          eth1Data,
          attestations.orElse(blockBodyLists.createAttestations()),
          proposerSlashings.orElse(blockBodyLists.createProposerSlashings()),
          attesterSlashings.orElse(blockBodyLists.createAttesterSlashings()),
          deposits,
          exits,
          transactions,
          terminalBlock,
          executionPayload,
          syncAggregate,
          blsToExecutionChanges,
          Optional.of(kzgCommitments),
          payloadAttestations,
          parentExecutionRequests,
          buildOnEmptyParent);
    }
  }

  public int getProposerIndexForSlot(final BeaconState preState, final UInt64 slot) {
    BeaconState state;
    try {
      state = spec.processSlots(preState, slot);
    } catch (SlotProcessingException | EpochProcessingException e) {
      throw new RuntimeException(e);
    }
    return spec.getBeaconProposerIndex(state, state.getSlot());
  }

  public Optional<ExecutionPayloadProposalData> getExecutionPayloadProposalData(final UInt64 slot) {
    return Optional.ofNullable(executionPayloadProposalDataCache.get(slot));
  }

  private ExecutionRequests getParentExecutionRequests(
      final UInt64 newSlot, final UInt64 parentSlot) {
    return Optional.ofNullable(executionPayloadProposalDataCache.get(parentSlot))
        .map(ExecutionPayloadProposalData::executionRequests)
        .orElseGet(() -> dataStructureUtil.emptyExecutionRequests(newSlot));
  }

  private SafeFuture<SignedBlockAndState> createNewBlock(
      final Signer signer,
      final UInt64 newSlot,
      final BeaconState state,
      final Bytes32 parentBlockSigningRoot,
      final Optional<Eth1Data> eth1Data,
      final SszList<Attestation> attestations,
      final SszList<ProposerSlashing> proposerSlashings,
      final SszList<AttesterSlashing> attesterSlashings,
      final Optional<SszList<Deposit>> deposits,
      final Optional<SszList<SignedVoluntaryExit>> exits,
      final Optional<List<Bytes>> transactions,
      final Optional<Bytes32> terminalBlock,
      final Optional<ExecutionPayload> executionPayload,
      final Optional<SyncAggregate> syncAggregate,
      final Optional<SszList<SignedBlsToExecutionChange>> blsToExecutionChanges,
      final Optional<SszList<SszKZGCommitment>> kzgCommitments,
      final Optional<SszList<PayloadAttestation>> payloadAttestations,
      final Optional<ExecutionRequests> parentExecutionRequests,
      final boolean buildOnEmptyParent)
      throws EpochProcessingException, SlotProcessingException {
    final UInt64 parentSlot = state.getSlot();
    final BeaconState blockSlotState = spec.processSlots(state, newSlot);

    final int proposerIndex = spec.getBeaconProposerIndex(blockSlotState, newSlot);
    return spec.createNewUnsignedBlock(
            newSlot,
            proposerIndex,
            blockSlotState,
            parentBlockSigningRoot,
            builder -> {
              setRandaoRevealAndEth1Operations(
                  builder,
                  signer,
                  newSlot,
                  proposerIndex,
                  state,
                  blockSlotState.getForkInfo(),
                  eth1Data,
                  deposits,
                  exits);
              builder
                  .graffiti(Bytes32.ZERO)
                  .attestations(attestations)
                  .proposerSlashings(proposerSlashings)
                  .attesterSlashings(attesterSlashings);
              if (builder.supportsSyncAggregate()) {
                builder.syncAggregate(
                    syncAggregate.orElse(
                        dataStructureUtil.emptySyncAggregateIfRequiredByState(blockSlotState)));
              }
              if (builder.supportsExecutionPayload()) {
                builder.executionPayload(
                    executionPayload.orElseGet(
                        () ->
                            createExecutionPayload(
                                newSlot, blockSlotState, transactions, terminalBlock)));
              }
              if (builder.supportsBlsToExecutionChanges()) {
                builder.blsToExecutionChanges(
                    blsToExecutionChanges.orElseGet(
                        () -> emptySignedBlsToExecutionChangesList(newSlot)));
              }
              if (builder.supportsKzgCommitments()) {
                builder.blobKzgCommitments(
                    kzgCommitments.orElseGet(dataStructureUtil::emptyBlobKzgCommitments));
              }
              if (builder.supportsExecutionRequests()) {
                builder.executionRequests(dataStructureUtil.randomExecutionRequests(newSlot));
              }
              if (builder.supportsSignedExecutionPayloadBid()) {
                final ExecutionRequests executionRequests = createExecutionRequests(newSlot);
                final ExecutionPayload payload =
                    executionPayload.orElseGet(
                        () ->
                            createExecutionPayload(
                                newSlot,
                                blockSlotState,
                                transactions,
                                terminalBlock,
                                Optional.of(executionRequests),
                                parentBlockSigningRoot,
                                buildOnEmptyParent));
                final ExecutionPayloadProposalData executionPayloadProposalData =
                    new ExecutionPayloadProposalData(
                        payload,
                        executionRequests,
                        kzgCommitments.orElseGet(dataStructureUtil::emptyBlobKzgCommitments));
                executionPayloadProposalDataCache.put(newSlot, executionPayloadProposalData);
                builder.signedExecutionPayloadBid(
                    createSignedExecutionPayloadBid(
                        newSlot, blockSlotState, executionPayloadProposalData));
              }
              if (builder.supportsPayloadAttestations()) {
                builder.payloadAttestations(
                    payloadAttestations.orElseGet(dataStructureUtil::emptyPayloadAttestations));
              }
              if (builder.supportsParentExecutionRequests()) {
                builder.parentExecutionRequests(
                    parentExecutionRequests.orElseGet(
                        () ->
                            buildOnEmptyParent
                                ? dataStructureUtil.emptyExecutionRequests(newSlot)
                                : getParentExecutionRequests(newSlot, parentSlot)));
              }
              return SafeFuture.COMPLETE;
            },
            BlockProductionPerformance.NOOP)
        .thenApply(
            newBlockAndState -> {
              final SignedBeaconBlock signedBlock =
                  signBlock(signer, newBlockAndState.getBlock(), blockSlotState.getForkInfo());
              return new SignedBlockAndState(signedBlock, newBlockAndState.getState());
            });
  }

  private SafeFuture<SignedBlockAndState> createNewBlockSkippingStateTransition(
      final Signer signer,
      final UInt64 newSlot,
      final BeaconState state,
      final Bytes32 parentBlockSigningRoot,
      final Optional<Eth1Data> eth1Data,
      final SszList<Attestation> attestations,
      final SszList<ProposerSlashing> proposerSlashings,
      final SszList<AttesterSlashing> attesterSlashings,
      final Optional<SszList<Deposit>> deposits,
      final Optional<SszList<SignedVoluntaryExit>> exits,
      final Optional<List<Bytes>> transactions,
      final Optional<Bytes32> terminalBlock,
      final Optional<ExecutionPayload> executionPayload,
      final Optional<SszList<SignedBlsToExecutionChange>> blsToExecutionChanges,
      final Optional<SszList<SszKZGCommitment>> kzgCommitments,
      final Optional<SszList<PayloadAttestation>> payloadAttestations,
      final Optional<ExecutionRequests> parentExecutionRequests,
      final boolean buildOnEmptyParent)
      throws EpochProcessingException, SlotProcessingException {
    final UInt64 parentSlot = state.getSlot();
    final BeaconState blockSlotState = spec.processSlots(state, newSlot);

    final int proposerIndex = spec.getBeaconProposerIndex(blockSlotState, newSlot);
    return spec.atSlot(newSlot)
        .getSchemaDefinitions()
        .getBeaconBlockBodySchema()
        .createBlockBody(
            builder -> {
              setRandaoRevealAndEth1Operations(
                  builder,
                  signer,
                  newSlot,
                  proposerIndex,
                  state,
                  state.getForkInfo(),
                  eth1Data,
                  deposits,
                  exits);
              builder
                  .graffiti(Bytes32.ZERO)
                  .attestations(attestations)
                  .proposerSlashings(proposerSlashings)
                  .attesterSlashings(attesterSlashings);
              if (builder.supportsSyncAggregate()) {
                builder.syncAggregate(
                    dataStructureUtil.emptySyncAggregateIfRequiredByState(blockSlotState));
              }
              if (builder.supportsExecutionPayload()) {
                builder.executionPayload(
                    executionPayload.orElseGet(
                        () ->
                            createExecutionPayload(
                                newSlot, blockSlotState, transactions, terminalBlock)));
              }
              if (builder.supportsBlsToExecutionChanges()) {
                builder.blsToExecutionChanges(
                    blsToExecutionChanges.orElseGet(
                        () -> emptySignedBlsToExecutionChangesList(newSlot)));
              }
              if (builder.supportsKzgCommitments()) {
                builder.blobKzgCommitments(
                    kzgCommitments.orElseGet(dataStructureUtil::emptyBlobKzgCommitments));
              }
              if (builder.supportsExecutionRequests()) {
                builder.executionRequests(dataStructureUtil.randomExecutionRequests(newSlot));
              }
              if (builder.supportsSignedExecutionPayloadBid()) {
                final ExecutionRequests executionRequests = createExecutionRequests(newSlot);
                final ExecutionPayload payload =
                    executionPayload.orElseGet(
                        () ->
                            createExecutionPayload(
                                newSlot,
                                blockSlotState,
                                transactions,
                                terminalBlock,
                                Optional.of(executionRequests),
                                parentBlockSigningRoot,
                                buildOnEmptyParent));
                final ExecutionPayloadProposalData executionPayloadProposalData =
                    new ExecutionPayloadProposalData(
                        payload,
                        executionRequests,
                        kzgCommitments.orElseGet(dataStructureUtil::emptyBlobKzgCommitments));
                executionPayloadProposalDataCache.put(newSlot, executionPayloadProposalData);
                builder.signedExecutionPayloadBid(
                    createSignedExecutionPayloadBid(
                        newSlot, blockSlotState, executionPayloadProposalData));
              }
              if (builder.supportsPayloadAttestations()) {
                builder.payloadAttestations(
                    payloadAttestations.orElseGet(dataStructureUtil::emptyPayloadAttestations));
              }
              if (builder.supportsParentExecutionRequests()) {
                builder.parentExecutionRequests(
                    parentExecutionRequests.orElseGet(
                        () ->
                            buildOnEmptyParent
                                ? dataStructureUtil.emptyExecutionRequests(newSlot)
                                : getParentExecutionRequests(newSlot, parentSlot)));
              }
              return SafeFuture.COMPLETE;
            })
        .thenApply(
            blockBody -> {
              final BeaconBlock block =
                  spec.atSlot(newSlot)
                      .getSchemaDefinitions()
                      .getBeaconBlockSchema()
                      .create(
                          newSlot,
                          UInt64.valueOf(proposerIndex),
                          parentBlockSigningRoot,
                          blockSlotState.hashTreeRoot(),
                          blockBody);

              final SignedBeaconBlock signedBlock = signBlock(signer, block, state.getForkInfo());
              final BeaconState updatedState =
                  state.updated(w -> w.setLatestBlockHeader(BeaconBlockHeader.fromBlock(block)));
              return new SignedBlockAndState(signedBlock, updatedState);
            });
  }

  private ExecutionPayload createExecutionPayload(
      final UInt64 newSlot,
      final BeaconState state,
      final Optional<List<Bytes>> transactions,
      final Optional<Bytes32> terminalBlock) {
    return createExecutionPayload(
        newSlot,
        state,
        transactions,
        terminalBlock,
        spec.isExecutionPayloadEnvelopeAvailableAtSlot(newSlot)
            ? Optional.of(createExecutionRequests(newSlot))
            : Optional.empty(),
        Bytes32.ZERO);
  }

  private ExecutionPayload createExecutionPayload(
      final UInt64 newSlot,
      final BeaconState state,
      final Optional<List<Bytes>> transactions,
      final Optional<Bytes32> terminalBlock,
      final Optional<ExecutionRequests> maybeExecutionRequests,
      final Bytes32 parentBeaconBlockRoot) {
    return createExecutionPayload(
        newSlot,
        state,
        transactions,
        terminalBlock,
        maybeExecutionRequests,
        parentBeaconBlockRoot,
        false);
  }

  /**
   * @param buildOnEmptyParent Gloas only: build on the parent's EMPTY variant, i.e. on the state's
   *     execution head, instead of on the parent's bid
   */
  private ExecutionPayload createExecutionPayload(
      final UInt64 newSlot,
      final BeaconState state,
      final Optional<List<Bytes>> transactions,
      final Optional<Bytes32> terminalBlock,
      final Optional<ExecutionRequests> maybeExecutionRequests,
      final Bytes32 parentBeaconBlockRoot,
      final boolean buildOnEmptyParent) {
    final SpecVersion specVersion = spec.atSlot(newSlot);
    final ExecutionPayloadSchema<?> schema =
        SchemaDefinitionsBellatrix.required(specVersion.getSchemaDefinitions())
            .getExecutionPayloadSchema();
    if (terminalBlock.isEmpty() && !isMergeTransitionComplete(state)) {
      return schema.getDefault();
    }

    final Bytes32 currentExecutionPayloadBlockHash =
        BeaconStateBellatrix.required(state)
            .getLatestExecutionPayloadHeader()
            .map(ExecutionPayloadHeader::getBlockHash)
            .orElseGet(
                () -> {
                  final BeaconStateGloas stateGloas = BeaconStateGloas.required(state);
                  final Bytes32 parentBidBlockHash =
                      stateGloas.getLatestExecutionPayloadBid().getBlockHash();
                  // A zero bid block hash commits to no payload (the Gloas genesis bid), so the
                  // parent can only be built on as EMPTY
                  return buildOnEmptyParent || parentBidBlockHash.isZero()
                      ? stateGloas.getLatestBlockHash()
                      : parentBidBlockHash;
                });

    if (!currentExecutionPayloadBlockHash.isZero() && terminalBlock.isPresent()) {
      throw new IllegalArgumentException("Merge already happened, cannot set terminal block hash");
    }
    final Bytes32 parentHash = terminalBlock.orElse(currentExecutionPayloadBlockHash);
    final UInt64 currentEpoch = specVersion.beaconStateAccessors().getCurrentEpoch(state);

    final ExecutionPayload payload =
        schema.createExecutionPayload(
            builder ->
                builder
                    .parentHash(parentHash)
                    .feeRecipient(Bytes20.ZERO)
                    .stateRoot(dataStructureUtil.randomBytes32())
                    .receiptsRoot(dataStructureUtil.randomBytes32())
                    .logsBloom(dataStructureUtil.randomBytes256())
                    .prevRandao(
                        specVersion.beaconStateAccessors().getRandaoMix(state, currentEpoch))
                    .blockNumber(newSlot)
                    .gasLimit(UInt64.valueOf(30_000_000L))
                    .gasUsed(UInt64.valueOf(30_000_000L))
                    .timestamp(
                        specVersion
                            .miscHelpers()
                            .computeTimeAtSlot(state.getGenesisTime(), newSlot))
                    .extraData(dataStructureUtil.randomBytes32())
                    .baseFeePerGas(UInt256.ONE)
                    .blockHash(dataStructureUtil.randomBytes32())
                    .transactions(transactions.orElse(Collections.emptyList()))
                    .withdrawals(List::of)
                    .blobGasUsed(() -> UInt64.ZERO)
                    .excessBlobGas(() -> UInt64.ZERO)
                    .blockAccessList(() -> emptyBlockAccessList)
                    .slotNumber(() -> newSlot));
    if (!spec.isExecutionPayloadEnvelopeAvailableAtSlot(newSlot)) {
      return payload;
    }
    return withComputedBlockHash(
        newSlot,
        payload,
        maybeExecutionRequests.orElseGet(() -> createExecutionRequests(newSlot)),
        parentBeaconBlockRoot);
  }

  private ExecutionPayload withComputedBlockHash(
      final UInt64 slot,
      final ExecutionPayload payload,
      final ExecutionRequests executionRequests,
      final Bytes32 parentBeaconBlockRoot) {
    final Bytes32 blockHash =
        ExecutionPayloadBlockHashCalculator.computeGloasBlockHash(
            payload,
            executionRequests,
            parentBeaconBlockRoot,
            spec.getExecutionRequestsDataCodec(slot));
    return dataStructureUtil.executionPayloadWithModifications(
        slot, payload, builder -> builder.blockHash(blockHash));
  }

  private Bytes createEmptyBlockAccessList() {
    final BytesValueRLPOutput rlpOutput = new BytesValueRLPOutput();
    rlpOutput.startList();
    rlpOutput.endList();
    return rlpOutput.encoded();
  }

  /**
   * A PQ block reveals the proposer's VRF proof for the slot, from the spec's placeholder VRF
   * trees, and has no eth1 data, deposits or exits. Earlier blocks carry the signer's RANDAO
   * reveal, and a stub eth1 vote and no deposits or exits unless given.
   */
  private void setRandaoRevealAndEth1Operations(
      final BeaconBlockBodyBuilder builder,
      final Signer signer,
      final UInt64 newSlot,
      final int proposerIndex,
      final BeaconState preState,
      final ForkInfo forkInfo,
      final Optional<Eth1Data> eth1Data,
      final Optional<SszList<Deposit>> deposits,
      final Optional<SszList<SignedVoluntaryExit>> exits) {
    if (builder instanceof BeaconBlockBodyBuilderPq builderPq) {
      checkArgument(
          eth1Data.isEmpty()
              && deposits.map(SszList::isEmpty).orElse(true)
              && exits.map(SszList::isEmpty).orElse(true),
          "A PQ block has no eth1 data, deposits or exits");
      builderPq.vrfRandaoReveal(
          VrfProofSchema.INSTANCE.create(PqTestVrfTrees.getProof(proposerIndex, newSlot)));
      return;
    }
    final UInt64 newEpoch = spec.computeEpochAtSlot(newSlot);
    final BeaconBlockBodyLists blockBodyLists = BeaconBlockBodyLists.ofSpecAtSlot(spec, newSlot);
    builder
        .randaoReveal(signer.createRandaoReveal(newEpoch, forkInfo).join())
        .eth1Data(eth1Data.orElseGet(() -> getEth1DataStub(preState, newEpoch)))
        .deposits(deposits.orElseGet(blockBodyLists::createDeposits))
        .voluntaryExits(exits.orElseGet(blockBodyLists::createVoluntaryExits));
  }

  /**
   * A PQ block is signed with the spec's test XMSS key of its proposer ({@link PqTestKeys}),
   * whichever key {@code signer} holds. Earlier blocks are signed by {@code signer}.
   */
  private SignedBeaconBlock signBlock(
      final Signer signer, final BeaconBlock block, final ForkInfo forkInfo) {
    if (spec.atSlot(block.getSlot())
        .getSchemaDefinitions()
        .getSignedBeaconBlockSchema()
        .isXmssSigned()) {
      return SignedBeaconBlock.create(
          spec,
          block,
          PqTestKeys.sign(
              block.getProposerIndex().intValue(),
              signingRootUtil.signingRootForSignBlock(block, forkInfo)));
    }
    return SignedBeaconBlock.create(spec, block, signer.signBlock(block, forkInfo).join());
  }

  private SszList<SignedBlsToExecutionChange> emptySignedBlsToExecutionChangesList(
      final UInt64 slot) {
    return BeaconBlockBodySchemaCapella.required(
            spec.atSlot(slot).getSchemaDefinitions().getBeaconBlockBodySchema())
        .getBlsToExecutionChangesSchema()
        .of();
  }

  private ExecutionRequests createExecutionRequests(final UInt64 newSlot) {
    if (spec.atSlot(newSlot).getMilestone().isGreaterThanOrEqualTo(SpecMilestone.PQ)) {
      // PQ's deposits need a preregistration and its exits a key, so a PQ chain asks for none
      return dataStructureUtil.emptyExecutionRequests(newSlot);
    }
    return dataStructureUtil
        .randomExecutionRequestsBuilder(newSlot)
        // Defaulting the builder requests to empty lists since builders can be onboarded randomly
        .builderDeposits(List::of)
        .builderExits(List::of)
        .build();
  }

  private SignedExecutionPayloadBid createSignedExecutionPayloadBid(
      final UInt64 newSlot,
      final BeaconState state,
      final ExecutionPayloadProposalData executionPayloadProposalData) {
    final SpecVersion specVersion = spec.atSlot(newSlot);
    final SchemaDefinitionsGloas schemaDefinitions =
        SchemaDefinitionsGloas.required(specVersion.getSchemaDefinitions());
    final ExecutionPayload executionPayload = executionPayloadProposalData.executionPayload();
    final SszList<SszKZGCommitment> kzgCommitments =
        schemaDefinitions
            .getExecutionPayloadBidSchema()
            .getBlobKzgCommitmentsSchema()
            .createFromElements(executionPayloadProposalData.kzgCommitments().asList());
    // self-building bid
    final ExecutionPayloadBid bid =
        schemaDefinitions
            .getExecutionPayloadBidSchema()
            .create(
                executionPayload.getParentHash(),
                state.getLatestBlockHeader().getRoot(),
                executionPayload.getBlockHash(),
                executionPayload.getPrevRandao(),
                executionPayload.getFeeRecipient(),
                executionPayload.getGasLimit(),
                BUILDER_INDEX_SELF_BUILD,
                newSlot,
                UInt64.ZERO,
                UInt64.ZERO,
                kzgCommitments,
                executionPayloadProposalData.executionRequests().hashTreeRoot());
    // A self-built bid carries the point at infinity, or from PQ the all-zero XMSS signature
    return schemaDefinitions.getSignedExecutionPayloadBidSchema().isXmssSigned()
        ? schemaDefinitions.getSignedExecutionPayloadBidSchema().create(bid, XmssSignature.empty())
        : schemaDefinitions
            .getSignedExecutionPayloadBidSchema()
            .create(bid, BLSSignature.infinity());
  }

  private Boolean isMergeTransitionComplete(final BeaconState state) {
    return spec.atSlot(state.getSlot()).miscHelpers().isMergeTransitionComplete(state);
  }

  private Eth1Data getEth1DataStub(final BeaconState state, final UInt64 currentEpoch) {
    final SpecConfig specConfig = spec.atSlot(state.getSlot()).getConfig();
    final int epochsPerPeriod = specConfig.getEpochsPerEth1VotingPeriod();
    UInt64 votingPeriod = currentEpoch.dividedBy(epochsPerPeriod);
    return new Eth1Data(
        Hash.sha256(SSZ.encodeUInt64(epochsPerPeriod)),
        state.getEth1DepositIndex(),
        Hash.sha256(Hash.sha256(SSZ.encodeUInt64(votingPeriod.longValue()))));
  }
}
