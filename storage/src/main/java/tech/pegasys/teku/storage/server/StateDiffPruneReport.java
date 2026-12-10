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

/**
 * What the offline drain of the state diff nodes has done so far, or did in all: the stored nodes
 * its scan saw, those among them it deleted, and the slot index entries it deleted.
 *
 * @param nodes the stored nodes the scan saw
 * @param deletedNodes the nodes deleted, outside the reconstruction chains of the finalized anchor
 *     and of the hot nodes; the supernodes they alone referenced are deleted too and not counted
 * @param deletedIndexEntries the entries of the slot index deleted
 */
public record StateDiffPruneReport(long nodes, long deletedNodes, long deletedIndexEntries) {}
