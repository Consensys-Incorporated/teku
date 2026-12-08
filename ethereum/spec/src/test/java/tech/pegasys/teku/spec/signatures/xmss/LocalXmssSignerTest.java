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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_AGGREGATE_AND_PROOF;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_BEACON_PROPOSER;
import static tech.pegasys.teku.spec.constants.PqConstants.LEAF_OFFSET_PROPOSER_PREFERENCES;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AggregateAndProofPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPq;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.AttestationPqSchema;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.PqAttestationSchemas;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssSecretKey;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSigningKey;

class LocalXmssSignerTest {

  private static final Spec SPEC = TestSpecFactory.createMinimalPq();
  private static final long ATTESTATION_TREE = 0;
  private static final long FIRST_PER_SLOT_TREE = 24576;
  // Loading a key builds its top tree, so one key serves every test; each test uses fresh leaves
  // through its own leaf record
  private static XmssSigningKey signingKey;

  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(SPEC);
  private final SigningRootUtil signingRootUtil = new SigningRootUtil(SPEC);
  private final MiscHelpersPq miscHelpers = (MiscHelpersPq) SPEC.getGenesisSpec().miscHelpers();
  private final Bytes32 vrfSeed = Bytes32.fromHexStringLenient("0x5eed");
  private final VrfTree vrfTree = VrfTree.derive(vrfSeed, 10, 4);
  private final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();

  @TempDir Path dir;
  private LocalXmssSigner signer;

  @BeforeAll
  static void loadKey() {
    signingKey =
        Xmss.loadSigningKey(
            XmssSecretKey.fromBytes(
                Bytes.fromHexString(
                    "0x0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20")));
  }

  @AfterAll
  static void closeKey() {
    signingKey.close();
  }

  @BeforeEach
  void setUp() {
    signer = createSigner(SPEC);
  }

  @Test
  void signBlock_signsAtTheProposerLeafOfItsSlot() {
    final BeaconBlock block = dataStructureUtil.randomBeaconBlock(UInt64.valueOf(12));

    final XmssSignature signature = safeJoin(signer.signBlock(block, forkInfo));

    assertVerifies(
        miscHelpers.computeXmssLeafIndex(block.getSlot(), LEAF_OFFSET_BEACON_PROPOSER),
        signingRootUtil.signingRootForSignBlock(block, forkInfo),
        signature);
  }

  @Test
  void signBlock_refusesASecondBlockForTheSameSlot() {
    final BeaconBlock block = dataStructureUtil.randomBeaconBlock(UInt64.valueOf(12));
    final BeaconBlock otherBlock = dataStructureUtil.randomBeaconBlock(UInt64.valueOf(12));
    safeJoin(signer.signBlock(block, forkInfo));

    assertThatSafeFuture(signer.signBlock(otherBlock, forkInfo))
        .isCompletedExceptionallyWith(XmssLeafReuseException.class);
    // The same block again may be re-signed, for example to re-broadcast it
    assertThatSafeFuture(signer.signBlock(block, forkInfo)).isCompleted();
  }

  @Test
  void signAttestationData_signsAtTheTargetEpochsLeaf() {
    final AttestationData attestationData = dataStructureUtil.randomAttestationData(UInt64.ONE);

    final XmssSignature signature = safeJoin(signer.signAttestationData(attestationData, forkInfo));

    assertVerifies(
        miscHelpers.computeXmssAttestationLeafIndex(attestationData.getTarget().getEpoch()),
        signingRootUtil.signingRootForSignAttestationData(attestationData, forkInfo),
        signature);
  }

  @Test
  void signAggregateAndProof_signsAtTheAggregateLeafOfItsSlot() {
    final PqAttestationSchemas schemas =
        SchemaDefinitionsPq.required(SPEC.getGenesisSchemaDefinitions()).getPqAttestationSchemas();
    final AttestationPqSchema attestationSchema = schemas.getAttestationSchema();
    final AttestationPq aggregate =
        attestationSchema.create(
            attestationSchema.getAggregationBitsSchema().ofBits(4, 1, 3),
            dataStructureUtil.randomAttestationData(UInt64.valueOf(9)),
            attestationSchema.getCommitteeBitsSchema().orElseThrow().ofBits(0));
    final AggregateAndProofPq aggregateAndProof =
        schemas
            .getAggregateAndProofSchema()
            .create(UInt64.valueOf(3), aggregate, Bytes.fromHexString("0x1234"));

    final XmssSignature signature =
        safeJoin(signer.signAggregateAndProof(aggregateAndProof, forkInfo));

    assertVerifies(
        miscHelpers.computeXmssLeafIndex(
            aggregate.getData().getSlot(), LEAF_OFFSET_AGGREGATE_AND_PROOF),
        signingRootUtil.signingRootForSignAggregateAndProofPq(aggregateAndProof, forkInfo),
        signature);
  }

  @Test
  void signProposerPreferences_refusesDifferentPreferencesForTheSameSlot() {
    final ProposerPreferences random = dataStructureUtil.randomProposerPreferences();
    final ProposerPreferences preferences =
        random
            .getSchema()
            .create(
                random.getDependentRoot(),
                UInt64.valueOf(20),
                random.getValidatorIndex(),
                random.getFeeRecipient(),
                random.getTargetGasLimit());
    final XmssSignature signature = safeJoin(signer.signProposerPreferences(preferences, forkInfo));
    assertVerifies(
        miscHelpers.computeXmssLeafIndex(
            preferences.getProposalSlot(), LEAF_OFFSET_PROPOSER_PREFERENCES),
        signingRootUtil.signingRootForSignProposerPreferences(preferences, forkInfo),
        signature);

    // As when the dependent root changes: the spec forbids signing the slot's preferences again
    final ProposerPreferences changed =
        preferences
            .getSchema()
            .create(
                dataStructureUtil.randomBytes32(),
                preferences.getProposalSlot(),
                preferences.getValidatorIndex(),
                preferences.getFeeRecipient(),
                preferences.getTargetGasLimit());
    assertThatSafeFuture(signer.signProposerPreferences(changed, forkInfo))
        .isCompletedExceptionallyWith(XmssLeafReuseException.class);
  }

  @Test
  void signProposerPreferences_refusesSlotsAnEarlierRecordCouldHaveSigned() {
    // As after the slashing protection directory was deleted at slot 13: preferences up to the end
    // of the next epoch may have been signed with the lost record
    final LocalXmssSigner signerWithNewRecord =
        new LocalXmssSigner(
            SPEC,
            signingKey,
            vrfTree,
            new LocalXmssLeafProtector(
                SyncDataAccessor.create(dir),
                dir,
                () ->
                    SafeFuture.completedFuture(
                        XmssLeafRecord.startingAt(SPEC, UInt64.valueOf(13)))),
            SYNC_RUNNER);
    final UInt64 firstAllowedSlot = SPEC.computeStartSlotAtEpoch(UInt64.valueOf(3));

    assertThatSafeFuture(
            signerWithNewRecord.signProposerPreferences(
                preferencesForSlot(firstAllowedSlot.minus(1)), forkInfo))
        .isCompletedExceptionallyWith(XmssLeafBeforeRecordStartException.class);
    assertThatSafeFuture(
            signerWithNewRecord.signProposerPreferences(
                preferencesForSlot(firstAllowedSlot), forkInfo))
        .isCompleted();
  }

  private ProposerPreferences preferencesForSlot(final UInt64 slot) {
    final ProposerPreferences random = dataStructureUtil.randomProposerPreferences();
    return random
        .getSchema()
        .create(
            random.getDependentRoot(),
            slot,
            random.getValidatorIndex(),
            random.getFeeRecipient(),
            random.getTargetGasLimit());
  }

  @Test
  void signAtReservedLeaf_usesEachReservedLeafOnceInOrder() {
    final Bytes32 first = Bytes32.fromHexStringLenient("0x01");
    final Bytes32 second = Bytes32.fromHexStringLenient("0x02");

    final XmssSignature firstSignature = safeJoin(signer.signAtReservedLeaf(first));
    final XmssSignature secondSignature = safeJoin(signer.signAtReservedLeaf(second));

    assertVerifies(UInt64.ZERO, first, firstSignature);
    assertVerifies(UInt64.ONE, second, secondSignature);
  }

  @Test
  void computeVrfProof_isTheTreesProof() {
    final List<Bytes32> proof = safeJoin(signer.computeVrfProof(UInt64.valueOf(77)));

    assertThat(proof).isEqualTo(vrfTree.computeProof(UInt64.valueOf(77)));
    assertThat(VrfTree.computeRootFromProof(proof, UInt64.valueOf(77)))
        .isEqualTo(vrfTree.getRoot());
  }

  @Test
  void signing_rejectsSlotsBeforeThePqFork() {
    final Spec specWithLaterPq = TestSpecFactory.createMinimalWithPqForkEpoch(UInt64.ONE);
    final LocalXmssSigner preForkSigner = createSigner(specWithLaterPq);
    final AttestationData attestationData = dataStructureUtil.randomAttestationData(UInt64.ZERO);

    assertThatThrownBy(() -> preForkSigner.signAttestationData(attestationData, forkInfo))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void prepareForSlot_preparesTheAttestationAndPerSlotTrees() {
    final XmssSigningKey key = keyThatBuildsEachTreeOnce();
    final LocalXmssSigner preparingSigner = createSigner(SPEC, key);

    assertThat(safeJoin(preparingSigner.prepareForSlot(UInt64.valueOf(12)))).isEqualTo(2);

    verify(key).prepare(XmssSigningKey.firstLeafOfBottomTree(ATTESTATION_TREE));
    verify(key).prepare(XmssSigningKey.firstLeafOfBottomTree(FIRST_PER_SLOT_TREE));
  }

  @Test
  void prepareForSlot_asksTheKeyAgainForTreesItHolds() {
    final StubAsyncRunner asyncRunner = new StubAsyncRunner();
    final XmssSigningKey key = keyThatBuildsEachTreeOnce();
    final LocalXmssSigner preparingSigner = createSigner(SPEC, key, asyncRunner);
    final SafeFuture<Integer> prepared = preparingSigner.prepareForSlot(UInt64.valueOf(12));
    asyncRunner.executeUntilDone();
    assertThat(safeJoin(prepared)).isEqualTo(2);

    // Slot 13 signs from the same two trees. The key is still asked, on the async runner, so it
    // keeps them among the trees it used last
    final SafeFuture<Integer> preparedAgain = preparingSigner.prepareForSlot(UInt64.valueOf(13));
    assertThat(preparedAgain).isNotDone();
    asyncRunner.executeUntilDone();

    assertThat(safeJoin(preparedAgain)).isZero();
    verify(key, times(2)).prepare(XmssSigningKey.firstLeafOfBottomTree(ATTESTATION_TREE));
    verify(key, times(2)).prepare(XmssSigningKey.firstLeafOfBottomTree(FIRST_PER_SLOT_TREE));
  }

  @Test
  void prepareForSlot_buildsATreeOnceForRequestsThatOverlap() {
    final StubAsyncRunner asyncRunner = new StubAsyncRunner();
    final XmssSigningKey key = keyThatBuildsEachTreeOnce();
    final LocalXmssSigner preparingSigner = createSigner(SPEC, key, asyncRunner);

    final SafeFuture<Integer> first = preparingSigner.prepareForSlot(UInt64.valueOf(12));
    final SafeFuture<Integer> second = preparingSigner.prepareForSlot(UInt64.valueOf(13));
    asyncRunner.executeUntilDone();

    assertThat(safeJoin(first) + safeJoin(second)).isEqualTo(2);
    verify(key).prepare(XmssSigningKey.firstLeafOfBottomTree(ATTESTATION_TREE));
    verify(key).prepare(XmssSigningKey.firstLeafOfBottomTree(FIRST_PER_SLOT_TREE));
  }

  @Test
  void prepareForSlot_buildsOnlyTheNewTreeWhenThePerSlotLeavesMoveOn() {
    final XmssSigningKey key = keyThatBuildsEachTreeOnce();
    final LocalXmssSigner preparingSigner = createSigner(SPEC, key);
    safeJoin(preparingSigner.prepareForSlot(UInt64.valueOf(4095)));

    assertThat(safeJoin(preparingSigner.prepareForSlot(UInt64.valueOf(4096)))).isEqualTo(1);

    verify(key).prepare(XmssSigningKey.firstLeafOfBottomTree(FIRST_PER_SLOT_TREE + 1));
  }

  @Test
  void prepareForSlot_countsOnlyTheTreesTheKeyHadToBuild() {
    // A key loaded from its tree cache holds the attestation tree already
    final XmssSigningKey key = mock(XmssSigningKey.class);
    when(key.prepare(XmssSigningKey.firstLeafOfBottomTree(ATTESTATION_TREE))).thenReturn(false);
    when(key.prepare(XmssSigningKey.firstLeafOfBottomTree(FIRST_PER_SLOT_TREE))).thenReturn(true);
    final LocalXmssSigner preparingSigner = createSigner(SPEC, key);

    assertThat(safeJoin(preparingSigner.prepareForSlot(UInt64.valueOf(12)))).isEqualTo(1);
  }

  @Test
  void prepareForSlot_triesAgainAfterAFailure() {
    final XmssSigningKey key = keyThatBuildsEachTreeOnce();
    when(key.prepare(XmssSigningKey.firstLeafOfBottomTree(ATTESTATION_TREE)))
        .thenThrow(new IllegalStateException("native failure"))
        .thenReturn(true);
    final LocalXmssSigner preparingSigner = createSigner(SPEC, key);

    assertThatSafeFuture(preparingSigner.prepareForSlot(UInt64.valueOf(12)))
        .isCompletedExceptionallyWith(IllegalStateException.class);
    // The failure did not stop the per-slot tree
    verify(key).prepare(XmssSigningKey.firstLeafOfBottomTree(FIRST_PER_SLOT_TREE));

    assertThat(safeJoin(preparingSigner.prepareForSlot(UInt64.valueOf(12)))).isEqualTo(1);
    verify(key, times(2)).prepare(XmssSigningKey.firstLeafOfBottomTree(ATTESTATION_TREE));
  }

  @Test
  void prepareForSlot_doesNothingBeforeThePqFork() {
    final XmssSigningKey key = mock(XmssSigningKey.class);
    final Spec specWithLaterPq = TestSpecFactory.createMinimalWithPqForkEpoch(UInt64.ONE);
    final LocalXmssSigner preForkSigner = createSigner(specWithLaterPq, key);

    assertThat(safeJoin(preForkSigner.prepareForSlot(UInt64.ZERO))).isZero();

    verifyNoInteractions(key);
  }

  /** A key with no trees yet: preparing a tree is true the first time, as for a real key. */
  private static XmssSigningKey keyThatBuildsEachTreeOnce() {
    final XmssSigningKey key = mock(XmssSigningKey.class);
    final Set<Long> builtTrees = new HashSet<>();
    when(key.prepare(any()))
        .thenAnswer(
            invocation -> builtTrees.add(XmssSigningKey.bottomTreeOf(invocation.getArgument(0))));
    return key;
  }

  private LocalXmssSigner createSigner(final Spec spec) {
    return createSigner(spec, signingKey);
  }

  private LocalXmssSigner createSigner(final Spec spec, final XmssSigningKey key) {
    return createSigner(spec, key, SYNC_RUNNER);
  }

  private LocalXmssSigner createSigner(
      final Spec spec, final XmssSigningKey key, final AsyncRunner asyncRunner) {
    return new LocalXmssSigner(
        spec,
        key,
        vrfTree,
        new LocalXmssLeafProtector(SyncDataAccessor.create(dir), dir),
        asyncRunner);
  }

  private void assertVerifies(
      final UInt64 leafIndex, final Bytes signingRoot, final XmssSignature signature) {
    assertThat(signature.getLeafIndex()).isEqualTo(leafIndex);
    assertThat(
            Xmss.verify(signingKey.getPublicKey(), leafIndex, Bytes32.wrap(signingRoot), signature))
        .isTrue();
  }
}
