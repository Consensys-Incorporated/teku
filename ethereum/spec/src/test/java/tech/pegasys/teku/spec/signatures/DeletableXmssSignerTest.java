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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.versions.pq.proofbroadcast.AggregateHeader;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssSignature;

class DeletableXmssSignerTest {
  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createMinimalGloas());

  private final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
  private final XmssSigner delegate = mock(XmssSigner.class);

  private final DeletableXmssSigner signer = new DeletableXmssSigner(delegate);

  @Test
  void signAttestationData_shouldDelegateWhileActive() {
    final AttestationData attestationData = dataStructureUtil.randomAttestationData();
    final SafeFuture<XmssSignature> signing = new SafeFuture<>();
    when(delegate.signAttestationData(attestationData, forkInfo)).thenReturn(signing);

    assertThatSafeFuture(signer.signAttestationData(attestationData, forkInfo)).isNotCompleted();
    verify(delegate).signAttestationData(attestationData, forkInfo);
  }

  @Test
  void signAggregateHeader_shouldDelegateWhileActive() {
    final AggregateHeader aggregateHeader = mock(AggregateHeader.class);
    final SafeFuture<XmssSignature> signing = new SafeFuture<>();
    when(delegate.signAggregateHeader(aggregateHeader, forkInfo)).thenReturn(signing);

    assertThatSafeFuture(signer.signAggregateHeader(aggregateHeader, forkInfo)).isNotCompleted();
    verify(delegate).signAggregateHeader(aggregateHeader, forkInfo);
  }

  @Test
  void delete_shouldDeleteDelegateAndRefuseFurtherRequests() {
    signer.delete();

    verify(delegate).delete();
    assertThatSafeFuture(signer.signAggregateHeader(mock(AggregateHeader.class), forkInfo))
        .isCompletedExceptionallyWith(SignerNotActiveException.class);
    verify(delegate, never()).signAggregateHeader(any(), any());
    assertThatSafeFuture(
            signer.signAttestationData(dataStructureUtil.randomAttestationData(), forkInfo))
        .isCompletedExceptionallyWith(SignerNotActiveException.class);
    assertThatSafeFuture(signer.signBlock(dataStructureUtil.randomBeaconBlock(6), forkInfo))
        .isCompletedExceptionallyWith(SignerNotActiveException.class);
    assertThatSafeFuture(signer.computeVrfProof(UInt64.ONE))
        .isCompletedExceptionallyWith(SignerNotActiveException.class);
    verify(delegate, never()).signAttestationData(any(), any());
    verify(delegate, never()).signBlock(any(), any());
    verify(delegate, never()).computeVrfProof(any());
  }
}
