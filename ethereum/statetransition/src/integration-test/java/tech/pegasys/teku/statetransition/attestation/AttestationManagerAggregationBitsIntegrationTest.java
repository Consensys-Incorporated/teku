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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static tech.pegasys.teku.networks.Eth2NetworkConfiguration.DEFAULT_MAX_QUEUE_PENDING_ATTESTATIONS;
import static tech.pegasys.teku.statetransition.attestation.AggregatingAttestationPool.DEFAULT_MAXIMUM_ATTESTATION_COUNT;
import static tech.pegasys.teku.storage.client.RecentChainDataTestUtil.storeTimeProvider;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.metrics.noop.NoOpMetricsSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.eventthread.InlineEventThread;
import tech.pegasys.teku.infrastructure.metrics.SettableLabelledGauge;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.attestation.ValidatableAttestation;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttestationSchema;
import tech.pegasys.teku.spec.datastructures.operations.SignedAggregateAndProof;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.schemas.SchemaDefinitions;
import tech.pegasys.teku.statetransition.attestation.utils.AggregatingAttestationPoolProfiler;
import tech.pegasys.teku.statetransition.forkchoice.ForkChoice;
import tech.pegasys.teku.statetransition.forkchoice.MergeTransitionBlockValidator;
import tech.pegasys.teku.statetransition.forkchoice.NoopForkChoiceNotifier;
import tech.pegasys.teku.statetransition.util.FutureItems;
import tech.pegasys.teku.statetransition.util.PendingAttestationPool;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.AggregateAttestationValidator;
import tech.pegasys.teku.statetransition.validation.AttestationValidator;
import tech.pegasys.teku.statetransition.validation.GossipValidationHelper;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;
import tech.pegasys.teku.statetransition.validation.signatures.SignatureVerificationService;
import tech.pegasys.teku.statetransition.validation.signatures.SimpleSignatureVerificationService;
import tech.pegasys.teku.statetransition.validatorcache.ActiveValidatorChannel;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

/**
 * Aggregates from gossip, decoded from their SSZ bytes, that vote for an unknown block and an
 * unknown target. Without state the committee can't be computed, so the only check on the length of
 * aggregation_bits before the aggregate is deferred to the pending pool is the stateless one.
 */
class AttestationManagerAggregationBitsIntegrationTest {

  private final Spec spec = TestSpecFactory.createMainnetFulu();
  private final int maxValidatorsPerCommittee =
      spec.getGenesisSpecConfig().getMaxValidatorsPerCommittee();
  private final StorageSystem storageSystem =
      InMemoryStorageSystemBuilder.create().specProvider(spec).numberOfValidators(64).build();
  private final RecentChainData recentChainData = storageSystem.recentChainData();

  private final AggregatingAttestationPool attestationPool =
      new AggregatingAttestationPoolV2(
          spec,
          recentChainData,
          new NoOpMetricsSystem(),
          DEFAULT_MAXIMUM_ATTESTATION_COUNT,
          AggregatingAttestationPoolProfiler.NOOP,
          Integer.MAX_VALUE,
          Integer.MAX_VALUE);
  private final PendingAttestationPool pendingAttestationPool =
      new PoolFactory(storageSystem.getMetricsSystem())
          .createPendingAttestationPool(spec, DEFAULT_MAX_QUEUE_PENDING_ATTESTATIONS);
  private final ForkChoice forkChoice =
      new ForkChoice(
          spec,
          storeTimeProvider(recentChainData),
          new InlineEventThread(),
          recentChainData,
          new NoopForkChoiceNotifier(),
          new MergeTransitionBlockValidator(spec, recentChainData),
          storageSystem.getMetricsSystem());
  private final FutureItems<ValidatableAttestation> futureAttestations =
      FutureItems.create(
          ValidatableAttestation::getEarliestSlotForForkChoiceProcessing,
          mock(SettableLabelledGauge.class),
          "attestations");
  private final SignatureVerificationService signatureVerificationService =
      new SimpleSignatureVerificationService();
  private final AttestationValidator attestationValidator =
      new AttestationValidator(
          spec,
          signatureVerificationService,
          new GossipValidationHelper(
              spec,
              storeTimeProvider(recentChainData),
              recentChainData,
              storageSystem.getMetricsSystem()),
          new ConcurrentHashMap<>(),
          Set.of());
  private final AttestationManager attestationManager =
      new AttestationManager(
          forkChoice,
          pendingAttestationPool,
          futureAttestations,
          attestationPool,
          attestationValidator,
          new AggregateAttestationValidator(
              spec, attestationValidator, signatureVerificationService),
          signatureVerificationService,
          mock(ActiveValidatorChannel.class));

  private final UInt64 attestationSlot = UInt64.valueOf(9);
  private long messageCounter = 0;

  @BeforeEach
  public void setup() {
    final UInt64 currentSlot = attestationSlot.plus(1);
    storageSystem.chainUpdater().initializeGenesis();
    storageSystem.chainUpdater().setCurrentSlot(currentSlot);
    pendingAttestationPool.onSlot(currentSlot);
    assertThat(attestationManager.start()).isCompleted();
  }

  @AfterEach
  public void cleanup() {
    assertThat(attestationManager.stop()).isCompleted();
  }

  @Test
  void shouldRejectAggregateWithMoreAggregationBitsThanMaxCommitteeSize() {
    final SchemaDefinitions schemaDefinitions = spec.atSlot(attestationSlot).getSchemaDefinitions();
    // The SSZ limit of the type covers every committee of the slot
    final int sszLimit =
        (int) schemaDefinitions.getAttestationSchema().getAggregationBitsSchema().getMaxLength();
    assertThat(sszLimit).isGreaterThan(maxValidatorsPerCommittee);

    for (final int aggregationBitsSize : new int[] {maxValidatorsPerCommittee + 1, sszLimit}) {
      assertThat(addAggregateFromGossip(aggregationBitsSize))
          .isCompletedWithValue(
              InternalValidationResult.reject(
                  "Aggregation bits size %s is greater than MAX_VALIDATORS_PER_COMMITTEE",
                  aggregationBitsSize));
    }
    assertThat(pendingAttestationPool.getAttestationsWaitingForBlock().size()).isZero();
  }

  @Test
  void shouldDeferAggregateWithMaxCommitteeSizeAggregationBits() {
    assertThat(addAggregateFromGossip(maxValidatorsPerCommittee))
        .isCompletedWithValue(InternalValidationResult.SAVE_FOR_FUTURE);
    assertThat(pendingAttestationPool.getAttestationsWaitingForBlock().size()).isOne();
  }

  private SafeFuture<InternalValidationResult> addAggregateFromGossip(
      final int aggregationBitsSize) {
    final SchemaDefinitions schemaDefinitions = spec.atSlot(attestationSlot).getSchemaDefinitions();
    final Bytes ssz = createAggregate(schemaDefinitions, aggregationBitsSize).sszSerialize();
    // Decoded from the wire bytes, as the gossip topic handler does
    final SignedAggregateAndProof decoded =
        schemaDefinitions.getSignedAggregateAndProofSchema().sszDeserialize(ssz);
    return attestationManager.addAggregate(
        ValidatableAttestation.aggregateFromNetwork(spec, decoded), Optional.empty());
  }

  private SignedAggregateAndProof createAggregate(
      final SchemaDefinitions schemaDefinitions, final int aggregationBitsSize) {
    final long id = ++messageCounter;
    final AttestationSchema<Attestation> attestationSchema =
        schemaDefinitions.getAttestationSchema();
    // Unknown, unique roots: nothing the node can check the aggregate against yet
    final AttestationData data =
        new AttestationData(
            attestationSlot,
            UInt64.ZERO,
            Bytes32.leftPad(Bytes.ofUnsignedLong(id)),
            new Checkpoint(UInt64.ZERO, Bytes32.ZERO),
            new Checkpoint(
                spec.computeEpochAtSlot(attestationSlot),
                Bytes32.rightPad(Bytes.ofUnsignedLong(id))));
    final Attestation aggregate =
        attestationSchema.create(
            attestationSchema.getAggregationBitsSchema().ofBits(aggregationBitsSize),
            data,
            BLSSignature.empty(),
            () -> attestationSchema.getCommitteeBitsSchema().orElseThrow().ofBits(0));
    return schemaDefinitions
        .getSignedAggregateAndProofSchema()
        .create(
            schemaDefinitions
                .getAggregateAndProofSchema()
                .create(UInt64.valueOf(id), aggregate, BLSSignature.empty()),
            BLSSignature.empty());
  }
}
