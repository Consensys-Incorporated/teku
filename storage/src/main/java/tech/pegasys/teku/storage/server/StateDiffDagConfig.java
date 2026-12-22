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

package tech.pegasys.teku.storage.server;

import static com.google.common.base.Preconditions.checkArgument;

/**
 * Configuration of state diff storage.
 *
 * @param enabled whether hot states are stored as state diff DAG nodes
 * @param retainedSlots the configured number of slots of finalized history to keep before the
 *     finalized checkpoint; 0 keeps all of it. State diff storage keeps all of it: a database that
 *     uses it, by this configuration or by its marker, refuses to open in a mode that stores
 *     finalized states when this is not 0
 */
public record StateDiffDagConfig(boolean enabled, long retainedSlots) {

  /** The refusal of a limited number of retained finalized states with state diff storage. */
  public static final String RETAINED_SLOTS_MESSAGE =
      "Cannot keep a limited number of finalized states with state diff storage: remove"
          + " --Xdata-storage-archive-finalized-states-retained";

  /** The refusal of the reconstruction of historic states with state diff storage. */
  public static final String RECONSTRUCT_HISTORIC_STATES_MESSAGE =
      "Cannot reconstruct historic states with state diff storage: the integration is not"
          + " available yet";

  public StateDiffDagConfig(final boolean enabled, final long retainedSlots) {
    checkArgument(retainedSlots >= 0, "Retained slots must not be negative: %s", retainedSlots);
    this.enabled = enabled;
    this.retainedSlots = retainedSlots;
  }

  public static StateDiffDagConfig disabled() {
    return new StateDiffDagConfig(false, 0);
  }
}
