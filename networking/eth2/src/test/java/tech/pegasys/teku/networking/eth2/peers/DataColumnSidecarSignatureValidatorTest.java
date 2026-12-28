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

package tech.pegasys.teku.networking.eth2.peers;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.BLSSignatureVerifier;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.ForkSchedule;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.constants.Domain;
import tech.pegasys.teku.spec.datastructures.blobs.DataColumnSidecar;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlockHeader;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.datacolumns.retriever.DataColumnReqResp.DasProposerKeyUnavailableException;
import tech.pegasys.teku.storage.client.RecentChainData;
import tech.pegasys.teku.storage.client.RecentChainData.BlockProposerSigningContext;

public class DataColumnSidecarSignatureValidatorTest {
  private final Spec spec = Mockito.mock(Spec.class);
  private final SpecConfig specConfig = mock(SpecConfig.class);
  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createMinimalFulu());

  private final RecentChainData recentChainData = mock(RecentChainData.class);
  private final BLSSignatureVerifier signatureVerifier = mock(BLSSignatureVerifier.class);

  private final UInt64 slot = UInt64.valueOf(42);
  private final UInt64 epoch = UInt64.valueOf(2);
  private final UInt64 proposerIndex = UInt64.valueOf(10);
  private final Bytes32 genesisValidatorsRoot = dataStructureUtil.randomBytes32();
  private final Bytes32 domain = dataStructureUtil.randomBytes32();
  private final Bytes signingRoot = dataStructureUtil.randomBytes32();
  private final BLSPublicKey proposerPubKey = dataStructureUtil.randomPublicKey();
  private final BlockProposerSigningContext signingContext =
      new BlockProposerSigningContext(proposerPubKey, genesisValidatorsRoot);

  private final SignedBeaconBlockHeader signedBeaconBlockHeader =
      dataStructureUtil.randomSignedBeaconBlockHeader(slot, proposerIndex);

  private final DataColumnSidecar dataColumnSidecar =
      dataStructureUtil.new RandomDataColumnSidecarBuilder()
          .signedBeaconBlockHeader(signedBeaconBlockHeader)
          .build();

  private final DataColumnSidecarSignatureValidator validator =
      new DataColumnSidecarSignatureValidator(spec, recentChainData);

  @BeforeEach
  void setUp() {
    final ForkSchedule forkSchedule = mock(ForkSchedule.class);
    final Fork fork = mock(Fork.class);

    setSigningContext(Optional.of(signingContext));

    when(spec.getForkSchedule()).thenReturn(forkSchedule);
    when(spec.computeEpochAtSlot(slot)).thenReturn(epoch);
    when(forkSchedule.getFork(epoch)).thenReturn(fork);
    when(spec.getDomain(Domain.BEACON_PROPOSER, epoch, fork, genesisValidatorsRoot))
        .thenReturn(domain);
    when(spec.computeSigningRoot(signedBeaconBlockHeader.getMessage(), domain))
        .thenReturn(signingRoot);

    when(spec.getSpecConfig(any())).thenReturn(specConfig);
    when(specConfig.getBLSSignatureVerifier()).thenReturn(signatureVerifier);
    // valid by default
    when(signatureVerifier.verify(
            proposerPubKey, signingRoot, signedBeaconBlockHeader.getSignature()))
        .thenReturn(true);
  }

  @Test
  void shouldReturnTrueInGloasWhenNoHeaderPresent() {
    final Spec spec = TestSpecFactory.createMinimalGloas();
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);

    DataColumnSidecar sidecar = dataStructureUtil.randomDataColumnSidecar();
    final SafeFuture<Boolean> result = validator.validateSignature(sidecar);

    assertThatSafeFuture(result).isCompletedWithValue(true);
    verifyNoInteractions(recentChainData, signatureVerifier);
  }

  @Test
  void shouldReturnTrueForValidSignature() {
    final SafeFuture<Boolean> result = validator.validateSignature(dataColumnSidecar);
    assertThatSafeFuture(result).isCompletedWithValue(true);
  }

  @Test
  void shouldReturnFalseForInvalidSignature() {

    when(signatureVerifier.verify(
            proposerPubKey, signingRoot, signedBeaconBlockHeader.getSignature()))
        .thenReturn(false);

    final SafeFuture<Boolean> result = validator.validateSignature(dataColumnSidecar);

    assertThatSafeFuture(result).isCompletedWithValue(false);
  }

  @Test
  void shouldVerifyAgainWhenProposerPublicKeyBecomesAvailable() {
    setSigningContext(Optional.empty());

    assertThatSafeFuture(validator.validateSignature(dataColumnSidecar))
        .isCompletedExceptionallyWith(DasProposerKeyUnavailableException.class);
    verifyNoInteractions(signatureVerifier);

    setSigningContext(Optional.of(signingContext));

    assertThatSafeFuture(validator.validateSignature(dataColumnSidecar)).isCompletedWithValue(true);
  }

  @Test
  void shouldCacheValidationForDifferentSidecarsWithSameSignedBlockHeader() {
    final DataColumnSidecar dataColumnSidecar2 =
        dataStructureUtil.new RandomDataColumnSidecarBuilder()
            .signedBeaconBlockHeader(signedBeaconBlockHeader)
            .build();

    assertThatSafeFuture(validator.validateSignature(dataColumnSidecar)).isCompletedWithValue(true);
    assertThatSafeFuture(validator.validateSignature(dataColumnSidecar2))
        .isCompletedWithValue(true);
    verify(signatureVerifier)
        .verify(proposerPubKey, signingRoot, signedBeaconBlockHeader.getSignature());
  }

  @Test
  void shouldVerifyAgainWhenProposerKeyChanges() {
    final BLSPublicKey otherPublicKey = dataStructureUtil.randomPublicKey();
    setSigningContext(
        Optional.of(new BlockProposerSigningContext(otherPublicKey, genesisValidatorsRoot)));
    assertThatSafeFuture(validator.validateSignature(dataColumnSidecar))
        .isCompletedWithValue(false);

    setSigningContext(Optional.of(signingContext));

    assertThatSafeFuture(validator.validateSignature(dataColumnSidecar)).isCompletedWithValue(true);
  }

  @Test
  void shouldNotCacheVerificationExceptions() {
    when(signatureVerifier.verify(
            proposerPubKey, signingRoot, signedBeaconBlockHeader.getSignature()))
        .thenThrow(new IllegalStateException())
        .thenReturn(true);

    assertThatSafeFuture(validator.validateSignature(dataColumnSidecar)).isCompletedExceptionally();
    assertThatSafeFuture(validator.validateSignature(dataColumnSidecar)).isCompletedWithValue(true);
  }

  private void setSigningContext(final Optional<BlockProposerSigningContext> context) {
    when(recentChainData.getBlockProposerSigningContext(
            dataColumnSidecar.getBeaconBlockRoot(), proposerIndex))
        .thenReturn(context);
  }
}
