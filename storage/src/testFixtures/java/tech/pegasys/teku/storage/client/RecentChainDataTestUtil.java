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

import tech.pegasys.teku.infrastructure.time.TimeProvider;

public final class RecentChainDataTestUtil {
  private RecentChainDataTestUtil() {}

  /** Creates a simulation clock that looks up the store lazily on every read. */
  public static TimeProvider storeTimeProvider(final RecentChainData recentChainData) {
    return () -> recentChainData.getStore().getTimeInMillis();
  }
}
