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

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class SlashingProtectedXmssSignerTest {
  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createMinimalGloas());

  private final BLSPublicKey publicKey = dataStructureUtil.randomPublicKey();
  private final XmssSigner delegate = mock(XmssSigner.class);
  private final SlashingProtector slashingProtector = mock(SlashingProtector.class);

  private final SlashingProtectedXmssSigner signer =
      new SlashingProtectedXmssSigner(publicKey, slashingProtector, delegate);

  @Test
  void delete_shouldCallDeleteOnDelegateAndEvictSigningRecord() {
    signer.delete();
    final InOrder inOrder = inOrder(delegate, slashingProtector);
    inOrder.verify(delegate).delete();
    inOrder.verify(slashingProtector).evictSigningRecord(publicKey);
  }
}
