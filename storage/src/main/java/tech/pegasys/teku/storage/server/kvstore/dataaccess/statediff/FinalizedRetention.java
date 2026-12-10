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

package tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff;

/** Which finalized-chain nodes of the state diff DAG are kept when the finalized anchor moves. */
public sealed interface FinalizedRetention {

  /** Prune mode: only the reconstruction chain of the anchor (spec 5.8). */
  static FinalizedRetention anchorChain() {
    return AnchorChain.INSTANCE;
  }

  /** Unbounded archive: every finalized node. */
  static FinalizedRetention all() {
    return All.INSTANCE;
  }

  /** See {@link #anchorChain()}. */
  enum AnchorChain implements FinalizedRetention {
    INSTANCE
  }

  /** See {@link #all()}. */
  enum All implements FinalizedRetention {
    INSTANCE
  }
}
