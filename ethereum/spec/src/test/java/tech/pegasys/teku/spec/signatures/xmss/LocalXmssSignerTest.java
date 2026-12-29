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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBlockAndState;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ProposerPreferences;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.logic.versions.pq.util.AttestationUtilPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsGloas;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;
import tech.pegasys.teku.xmss.XmssSigningKey;

/**
 * Each PQ message signed in process verifies as the spec checks it, and takes a new leaf (PQ
 * validator.md and builder.md).
 */
class LocalXmssSignerTest {
  private static final Spec SPEC = TestSpecFactory.createMinimalPq();
  private static final int VALIDATOR_COUNT = 64;

  private static SignedBlockAndState genesis;
  private static SignedBlockAndState block1;
  private static ExecutionPayloadEnvelope envelope1;

  private final List<XmssSigningKey> signingKeys = new ArrayList<>();
  private Optional<LocalXmssLeafCounters> leafCounters = Optional.empty();

  @TempDir Path dir;

  @BeforeAll
  static void buildChain() {
    final ChainBuilder chainBuilder =
        ChainBuilder.create(
            SPEC, new MockStartValidatorKeyPairFactory().generateKeyPairs(0, VALIDATOR_COUNT));
    genesis = chainBuilder.generateGenesis();
    block1 = chainBuilder.generateBlockAtSlot(1);
    envelope1 = chainBuilder.getExecutionPayloadAtSlot(UInt64.ONE).orElseThrow().getMessage();
  }

  @AfterEach
  void closeKeys() throws IOException {
    signingKeys.forEach(XmssSigningKey::close);
    closeLeafCounters();
  }

  private void closeLeafCounters() throws IOException {
    if (leafCounters.isPresent()) {
      leafCounters.get().close();
      leafCounters = Optional.empty();
    }
  }

  @Test
  void signsABlockThatTheStateTransitionAccepts() throws Exception {
    final BeaconBlock block = block1.getBlock().getMessage();
    final XmssSignature signature =
        safeJoin(
            signer(block.getProposerIndex().intValue())
                .signBlock(block, block1.getState().getForkInfo()));

    final BeaconState postState =
        SPEC.processBlock(
            genesis.getState(),
            SignedBeaconBlock.create(SPEC, block, signature),
            BLSSignatureVerifier.SIMPLE,
            Optional.empty());

    assertThat(postState.hashTreeRoot()).isEqualTo(block1.getState().hashTreeRoot());
    // A new key's counter starts at the first leaf of the test keys' range
    // The first leaf of the key's range is its proof of possession's
    assertThat(signature.getLeafIndex()).isEqualTo(PqTestKeys.FIRST_LEAF.plus(1));
  }

  @Test
  void signsAnAttestationThatABlockAccepts() throws Exception {
    // A block of the next slot includes it
    final BeaconState state = SPEC.processSlots(block1.getState(), UInt64.valueOf(2));
    final AttestationData data =
        SPEC.getGenericAttestationData(
            UInt64.ONE, state, block1.getBlock().getMessage(), UInt64.ZERO);
    final int attester = SPEC.getBeaconCommittee(state, UInt64.ONE, UInt64.ZERO).getInt(0);

    final XmssSignature signature =
        safeJoin(signer(attester).signAttestationData(data, state.getForkInfo()));

    final SingleAttestation single =
        SPEC.getGenesisSchemaDefinitions()
            .toVersionElectra()
            .orElseThrow()
            .getSingleAttestationSchema()
            .create(UInt64.ZERO, UInt64.valueOf(attester), data, signature);
    assertThat(
            AttestationUtilPq.required(SPEC.getGenesisSpec().getAttestationUtil())
                .isValidSingleAttestationForBlock(state, single))
        .isTrue();
  }

  @Test
  void signsAPayloadAttestationMessageThatVerifies() throws Exception {
    final BeaconState state = block1.getState();
    final PayloadAttestationData data =
        schemaDefinitions()
            .getPayloadAttestationDataSchema()
            .create(block1.getRoot(), UInt64.ONE, true, true);

    final XmssSignature signature =
        safeJoin(signer(5).signPayloadAttestationData(data, state.getForkInfo()));

    // get_domain(state, DOMAIN_PTC_ATTESTER, compute_epoch_at_slot(data.slot))
    final Bytes32 domain =
        SPEC.getDomain(
            Domain.PTC_ATTESTER, UInt64.ZERO, state.getFork(), state.getGenesisValidatorsRoot());
    assertVerifies(5, data, domain, signature);
  }

  @Test
  void signsProposerPreferencesThatVerify() throws Exception {
    final BeaconState state = block1.getState();
    final ProposerPreferences preferences =
        schemaDefinitions()
            .getProposerPreferencesSchema()
            .create(
                Bytes32.repeat((byte) 0x0d),
                UInt64.valueOf(9),
                UInt64.valueOf(6),
                new DataStructureUtil(SPEC).randomEth1Address(),
                UInt64.valueOf(30_000_000));

    final XmssSignature signature =
        safeJoin(signer(6).signProposerPreferences(preferences, state.getForkInfo()));

    // compute_domain(DOMAIN_PROPOSER_PREFERENCES, compute_fork_version(proposal_epoch), gvr): PQ
    // starts at genesis, so epoch 1 has PQ's fork version
    final Bytes32 domain =
        SPEC.getGenesisSpec()
            .miscHelpers()
            .computeDomain(
                Domain.PROPOSER_PREFERENCES,
                SPEC.getGenesisSpecConfig().getIzarForkVersion(),
                state.getGenesisValidatorsRoot());
    assertVerifies(6, preferences, domain, signature);
  }

  @Test
  void signsASelfBuiltEnvelopeThatVerifies() throws Exception {
    final int proposer = block1.getBlock().getProposerIndex().intValue();
    final XmssSignature signature =
        safeJoin(
            signer(proposer)
                .signExecutionPayloadEnvelope(envelope1, block1.getState().getForkInfo()));

    assertThat(
            SPEC.getExecutionPayloadVerifier(UInt64.ONE)
                .verifyExecutionPayloadEnvelopeSignature(
                    block1.getState(),
                    schemaDefinitions()
                        .getSignedExecutionPayloadEnvelopeSchema()
                        .create(envelope1, signature),
                    BLSSignatureVerifier.SIMPLE))
        .isTrue();
  }

  @Test
  void takesANewLeafForEachSignatureAcrossRestarts() throws Exception {
    final BeaconState state = block1.getState();
    final AttestationData data =
        SPEC.getGenericAttestationData(
            UInt64.ONE, state, block1.getBlock().getMessage(), UInt64.ZERO);
    final XmssSigner signer = signer(7);

    final XmssSignature first = safeJoin(signer.signAttestationData(data, state.getForkInfo()));
    // The same message again still takes a new leaf
    final XmssSignature second = safeJoin(signer.signAttestationData(data, state.getForkInfo()));
    final XmssSignature afterRestart =
        safeJoin(signer(7).signAttestationData(data, state.getForkInfo()));

    assertThat(List.of(first, second, afterRestart))
        .extracting(XmssSignature::getLeafIndex)
        .containsExactly(
            PqTestKeys.FIRST_LEAF.plus(1),
            PqTestKeys.FIRST_LEAF.plus(2),
            PqTestKeys.FIRST_LEAF.plus(3));
  }

  @Test
  void signsNothingWhenTheLeafCannotBeRecorded() {
    final XmssLeafCounters failingCounters = mock(XmssLeafCounters.class);
    when(failingCounters.takeNextLeaf(any(), any(), any()))
        .thenReturn(SafeFuture.failedFuture(new IOException("disk full")));
    final XmssSigner signer =
        new LocalXmssSigner(SPEC, signingKey(8), failingCounters, SYNC_RUNNER);

    assertThatSafeFuture(
            signer.signBlock(block1.getBlock().getMessage(), block1.getState().getForkInfo()))
        .isCompletedExceptionallyWith(IOException.class);
  }

  @Test
  void refusesAMessageWithoutAPqSigningRootBeforeTakingALeaf() {
    final Spec hezeSpec = TestSpecFactory.createMinimalHeze();
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(hezeSpec);
    final XmssLeafCounters counters = mock(XmssLeafCounters.class);
    final XmssSigner signer = new LocalXmssSigner(hezeSpec, signingKey(9), counters, SYNC_RUNNER);

    assertThatSafeFuture(
            signer.signAttestationData(
                dataStructureUtil.randomAttestationData(), dataStructureUtil.randomForkInfo()))
        .isCompletedExceptionallyWith(IllegalArgumentException.class);
    verifyNoInteractions(counters);
  }

  private void assertVerifies(
      final int validatorIndex,
      final SszData message,
      final Bytes32 domain,
      final XmssSignature signature) {
    final Bytes signingRoot =
        SPEC.getGenesisSpec().miscHelpers().computeSigningRoot(message, domain);
    assertThat(
            XmssSignatureVerifier.LEAN_XMSS.verify(
                PqTestKeys.getPublicKey(validatorIndex), signingRoot, signature))
        .isTrue();
  }

  // The signer of a node that starts just before genesis and signs just after it
  private XmssSigner signer(final int validatorIndex) throws IOException {
    closeLeafCounters();
    final UInt64 genesisTime = UInt64.valueOf(1_000);
    final StubTimeProvider timeProvider = StubTimeProvider.withTimeInSeconds(genesisTime.minus(1));
    final LocalXmssLeafCounters counters =
        new LocalXmssLeafCounters(
            SyncDataAccessor.create(dir),
            dir,
            new XmssLeafLimit(SPEC, timeProvider, () -> SafeFuture.completedFuture(genesisTime)));
    leafCounters = Optional.of(counters);
    final XmssSigningKey signingKey = signingKey(validatorIndex);
    counters.openCounter(signingKey.getPublicKey());
    timeProvider.advanceTimeBySeconds(1);
    return new LocalXmssSigner(SPEC, signingKey, counters, SYNC_RUNNER);
  }

  private XmssSigningKey signingKey(final int validatorIndex) {
    final XmssSigningKey signingKey = PqTestKeys.loadSigningKey(validatorIndex);
    signingKeys.add(signingKey);
    return signingKey;
  }

  private static SchemaDefinitionsGloas schemaDefinitions() {
    return SchemaDefinitionsGloas.required(SPEC.getGenesisSchemaDefinitions());
  }
}
