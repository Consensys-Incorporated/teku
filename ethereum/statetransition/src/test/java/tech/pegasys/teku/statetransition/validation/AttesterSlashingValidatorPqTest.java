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

package tech.pegasys.teku.statetransition.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.versions.pq.BeaconBlockBodyPq;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestationSchema;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.generator.ChainBuilder;
import tech.pegasys.teku.spec.generator.ChainBuilder.BlockOptions;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.util.pq.PqTestKeys;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * The PQ attester slashing topic rejects a slashing with more signatures than a block can carry
 * (p2p-interface.md, attester_slashing). Ports the gossip cases of the spec's
 * test_attester_slashing_gossip, signed with the test XMSS keys.
 */
class AttesterSlashingValidatorPqTest {
  private static final int VALIDATOR_COUNT = 64;
  // Small enough for 64 validators to exceed
  private static final int MAX_SIGNATURES = 16;
  private static final String TOO_MANY = "too many attester slashing signatures";

  private final Map<String, XmssSignature> signatures = new HashMap<>();

  @Test
  void rejectsAnOversizedAttesterSlashing() {
    final Spec spec = specWithSignatureLimit(MAX_SIGNATURES);
    final ChainBuilder chainBuilder = genesis(spec);
    final AttesterSlashing slashing =
        doubleVote(
            spec, chainBuilder, range(MAX_SIGNATURES / 2 + 1), range(MAX_SIGNATURES / 2 + 1));

    final InternalValidationResult result = validate(spec, chainBuilder, slashing);

    assertThat(result.isReject()).isTrue();
    assertThat(result.getDescription()).contains(TOO_MANY);
  }

  @Test
  void acceptsATrimmedAttesterSlashingThatABlockThenIncludes() {
    final Spec spec = specWithSignatureLimit(MAX_SIGNATURES);
    final ChainBuilder chainBuilder = genesis(spec);
    final List<Integer> indices = range(MAX_SIGNATURES / 2);
    final AttesterSlashing slashing = doubleVote(spec, chainBuilder, indices, indices);

    assertThat(validate(spec, chainBuilder, slashing).isAccept()).isTrue();

    final BeaconBlockBodyPq body =
        BeaconBlockBodyPq.required(
            chainBuilder
                .generateBlockAtSlot(1, BlockOptions.create().addAttesterSlashing(slashing))
                .getBlock()
                .getMessage()
                .getBody());
    assertThat(BeaconStateAccessorsPq.getAttestationSignatureCount(body)).isEqualTo(MAX_SIGNATURES);
    final BeaconState state = chainBuilder.getLatestBlockAndState().getState();
    for (final int index : indices) {
      assertThat(state.getValidators().get(index).isSlashed()).isTrue();
    }
  }

  @Test
  void rejectsASlashingOneSignatureOverItsOwnLimitAndAcceptsOneAtIt() {
    final Spec spec =
        TestSpecFactory.createMinimalPq(); // the preset: 64 slashing signatures, 128 in all
    final SpecConfigPq config = SpecConfigPq.required(spec.getGenesisSpecConfig());
    final int limit = config.getMaxAttesterSlashingSignaturesPerBlock();
    assertThat(limit).isLessThan(config.getMaxAttestationSignaturesPerBlock());
    final int half = limit / 2;
    final ChainBuilder chainBuilder = genesis(spec);

    final InternalValidationResult over =
        validate(spec, chainBuilder, doubleVote(spec, chainBuilder, range(half), range(half + 1)));
    assertThat(over.isReject()).isTrue();
    assertThat(over.getDescription()).contains(TOO_MANY);

    final InternalValidationResult at =
        validate(spec, chainBuilder, doubleVote(spec, chainBuilder, range(half), range(half)));
    assertThat(at.isAccept()).isTrue();
  }

  @Test
  void rejectsAnOversizedSlashingEvenWhenItsIndicesWereSeen() {
    final Spec spec = specWithSignatureLimit(MAX_SIGNATURES);
    final ChainBuilder chainBuilder = genesis(spec);
    final AttesterSlashingValidator validator = validator(spec, chainBuilder);
    final List<Integer> indices = range(MAX_SIGNATURES / 2);
    assertThat(
            safeJoin(validator.validateForGossip(doubleVote(spec, chainBuilder, indices, indices)))
                .isAccept())
        .isTrue();

    // The size check comes before the check for indices already seen
    final InternalValidationResult result =
        safeJoin(
            validator.validateForGossip(
                doubleVote(spec, chainBuilder, range(MAX_SIGNATURES / 2 + 1), indices)));
    assertThat(result.isReject()).isTrue();
    assertThat(result.getDescription()).contains(TOO_MANY);
  }

  private static Spec specWithSignatureLimit(final int maxSignatures) {
    return TestSpecFactory.createMinimalPq(
        builder ->
            builder.pqBuilder(
                pq ->
                    pq.maxAttestationSignaturesPerBlock(maxSignatures)
                        .maxAttesterSlashingSignaturesPerBlock(maxSignatures)));
  }

  private static ChainBuilder genesis(final Spec spec) {
    final ChainBuilder chainBuilder =
        ChainBuilder.create(
            spec, new MockStartValidatorKeyPairFactory().generateKeyPairs(0, VALIDATOR_COUNT));
    chainBuilder.generateGenesis();
    return chainBuilder;
  }

  private static AttesterSlashingValidator validator(
      final Spec spec, final ChainBuilder chainBuilder) {
    final RecentChainData recentChainData = mock(RecentChainData.class);
    when(recentChainData.getBestState())
        .thenReturn(Optional.of(SafeFuture.completedFuture(chainBuilder.getGenesis().getState())));
    final GossipValidationHelper gossipValidationHelper = mock(GossipValidationHelper.class);
    when(gossipValidationHelper.getMaxCurrentSlot()).thenReturn(UInt64.ZERO);
    return new AttesterSlashingValidator(
        recentChainData, spec, gossipValidationHelper, AttesterSlashingRejection.ENABLED);
  }

  private static InternalValidationResult validate(
      final Spec spec, final ChainBuilder chainBuilder, final AttesterSlashing slashing) {
    return safeJoin(validator(spec, chainBuilder).validateForGossip(slashing));
  }

  /** Two votes in epoch 0 for different heads, as get_valid_attester_slashing_by_indices makes. */
  private AttesterSlashing doubleVote(
      final Spec spec,
      final ChainBuilder chainBuilder,
      final List<Integer> attesters1,
      final List<Integer> attesters2) {
    final Checkpoint target = new Checkpoint(UInt64.ZERO, Bytes32.ZERO);
    final AttestationData data1 =
        new AttestationData(UInt64.ONE, UInt64.ZERO, Bytes32.repeat((byte) 0x01), target, target);
    final AttestationData data2 =
        new AttestationData(UInt64.ONE, UInt64.ZERO, Bytes32.repeat((byte) 0x02), target, target);
    final BeaconState state = chainBuilder.getGenesis().getState();
    return spec.getGenesisSchemaDefinitions()
        .getAttesterSlashingSchema()
        .create(
            indexedAttestation(spec, state, data1, attesters1),
            indexedAttestation(spec, state, data2, attesters2));
  }

  private IndexedAttestation indexedAttestation(
      final Spec spec,
      final BeaconState state,
      final AttestationData data,
      final List<Integer> attesters) {
    final SigningRootUtil signingRootUtil = new SigningRootUtil(spec);
    final List<XmssSignature> attesterSignatures =
        attesters.stream()
            .map(
                attester ->
                    signatures.computeIfAbsent(
                        attester + "/" + data.hashTreeRoot(),
                        __ ->
                            PqTestKeys.sign(
                                attester,
                                signingRootUtil.signingRootForSignAttestationData(
                                    data, state.getForkInfo()))))
            .toList();
    final IndexedAttestationSchema schema =
        spec.getGenesisSchemaDefinitions().getIndexedAttestationSchema();
    return schema.create(
        schema.getAttestingIndicesSchema().of(attesters.stream().map(UInt64::valueOf).toList()),
        data,
        attesterSignatures);
  }

  private static List<Integer> range(final int count) {
    return IntStream.range(0, count).boxed().toList();
  }
}
