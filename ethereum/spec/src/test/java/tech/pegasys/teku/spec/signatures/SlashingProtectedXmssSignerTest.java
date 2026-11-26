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

package tech.pegasys.teku.spec.signatures;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssSignature;

class SlashingProtectedXmssSignerTest {
  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createMinimalGloas());

  private final BLSPublicKey publicKey = dataStructureUtil.randomPublicKey();
  private final XmssSigner delegate = mock(XmssSigner.class);
  private final SlashingProtector slashingProtector = mock(SlashingProtector.class);

  private final SlashingProtectedXmssSigner signer =
      new SlashingProtectedXmssSigner(publicKey, slashingProtector, delegate);

  @Test
  void signAggregateHeader_shouldDelegateWithoutSlashingProtection() {
    // As signAggregateAndProof, which it replaces: an aggregate is not slashable
    final AggregateHeader aggregateHeader = mock(AggregateHeader.class);
    final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
    final SafeFuture<XmssSignature> signing = new SafeFuture<>();
    when(delegate.signAggregateHeader(aggregateHeader, forkInfo)).thenReturn(signing);

    assertThat(signer.signAggregateHeader(aggregateHeader, forkInfo)).isSameAs(signing);
    verifyNoInteractions(slashingProtector);
  }

  @Test
  void delete_shouldDeleteDelegateAndLeaveEvictionToBlsSigner() {
    signer.delete();
    verify(delegate).delete();
    verifyNoInteractions(slashingProtector);
  }
}
