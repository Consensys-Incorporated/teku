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

package tech.pegasys.teku.storage.client;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.storage.client.RecentChainDataTestUtil.storeTimeProvider;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.generator.ChainBuilder;

class RecentChainDataTestUtilTest {
  private final Spec spec = TestSpecFactory.createMinimalPhase0();
  private final RecentChainData recentChainData = MemoryOnlyRecentChainData.create(spec);
  private final ChainUpdater chainUpdater =
      new ChainUpdater(recentChainData, ChainBuilder.create(spec), spec);

  @Test
  void storeTimeProvider_shouldDeferStoreLookupUntilTimeIsRead() {
    assertThat(recentChainData.isPreGenesis()).isTrue();

    final TimeProvider timeProvider = storeTimeProvider(recentChainData);
    chainUpdater.initializeGenesis(false);

    assertThat(timeProvider.getTimeInMillis()).isEqualTo(UInt64.ZERO);
  }

  @Test
  void storeTimeProvider_shouldReadUpdatedStoreTime() {
    chainUpdater.initializeGenesis(false);
    chainUpdater.setTimeMillis(UInt64.valueOf(1234));
    final TimeProvider timeProvider = storeTimeProvider(recentChainData);

    assertThat(timeProvider.getTimeInMillis()).isEqualTo(UInt64.valueOf(1234));

    chainUpdater.setTimeMillis(UInt64.valueOf(5678));

    assertThat(timeProvider.getTimeInMillis()).isEqualTo(UInt64.valueOf(5678));
  }
}
