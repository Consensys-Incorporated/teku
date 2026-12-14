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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.SlashableConditionException;
import tech.pegasys.teku.spec.signatures.SlashingProtector;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssSignature;

/** Blocks and attestations pass the validator's slashing protection before a leaf is spent. */
class SlashingProtectedXmssSignerTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BLSPublicKey validator = dataStructureUtil.randomPublicKey();
  private final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
  private final XmssSignature signature = dataStructureUtil.randomXmssSignature();
  private final SlashingProtector slashingProtector = mock(SlashingProtector.class);
  private final XmssSigner delegate = mock(XmssSigner.class);
  private final XmssSigner signer =
      new SlashingProtectedXmssSigner(validator, slashingProtector, delegate);

  @Test
  void signsABlockTheRecordAllows() {
    final BeaconBlock block = dataStructureUtil.randomBeaconBlock();
    when(slashingProtector.maySignBlock(
            validator, forkInfo.getGenesisValidatorsRoot(), block.getSlot()))
        .thenReturn(SafeFuture.completedFuture(true));
    when(delegate.signBlock(block, forkInfo)).thenReturn(SafeFuture.completedFuture(signature));

    assertThatSafeFuture(signer.signBlock(block, forkInfo)).isCompletedWithValue(signature);
  }

  @Test
  void refusesASlashableBlockWithoutSigning() {
    final BeaconBlock block = dataStructureUtil.randomBeaconBlock();
    when(slashingProtector.maySignBlock(
            validator, forkInfo.getGenesisValidatorsRoot(), block.getSlot()))
        .thenReturn(SafeFuture.completedFuture(false));

    assertThatSafeFuture(signer.signBlock(block, forkInfo))
        .isCompletedExceptionallyWith(SlashableConditionException.class);
    verifyNoInteractions(delegate);
  }

  @Test
  void signsAnAttestationTheRecordAllows() {
    final AttestationData data = dataStructureUtil.randomAttestationData();
    when(slashingProtector.maySignAttestation(
            validator,
            forkInfo.getGenesisValidatorsRoot(),
            data.getSource().getEpoch(),
            data.getTarget().getEpoch()))
        .thenReturn(SafeFuture.completedFuture(true));
    when(delegate.signAttestationData(data, forkInfo))
        .thenReturn(SafeFuture.completedFuture(signature));

    assertThatSafeFuture(signer.signAttestationData(data, forkInfo))
        .isCompletedWithValue(signature);
  }

  @Test
  void refusesASlashableAttestationWithoutSigning() {
    final AttestationData data = dataStructureUtil.randomAttestationData();
    when(slashingProtector.maySignAttestation(
            validator,
            forkInfo.getGenesisValidatorsRoot(),
            data.getSource().getEpoch(),
            data.getTarget().getEpoch()))
        .thenReturn(SafeFuture.completedFuture(false));

    assertThatSafeFuture(signer.signAttestationData(data, forkInfo))
        .isCompletedExceptionallyWith(SlashableConditionException.class);
    verifyNoInteractions(delegate);
  }

  @Test
  void passesOtherMessagesStraightThrough() {
    final PayloadAttestationData data = dataStructureUtil.randomPayloadAttestationData();
    when(delegate.signPayloadAttestationData(data, forkInfo))
        .thenReturn(SafeFuture.completedFuture(signature));

    assertThatSafeFuture(signer.signPayloadAttestationData(data, forkInfo))
        .isCompletedWithValue(signature);
    verify(delegate).signPayloadAttestationData(data, forkInfo);
    verifyNoInteractions(slashingProtector);
    assertThat(signer.getPublicKey()).isEqualTo(delegate.getPublicKey());
  }
}
