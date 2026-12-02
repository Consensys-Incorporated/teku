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
 * What {@link Database#pruneStateDiffs} has done so far, or did in all: the state diff nodes it
 * read and those among them it deleted.
 *
 * @param nodes the stored nodes read
 * @param deletedNodes the nodes deleted, outside the reconstruction chains of the finalized anchor
 *     and of the hot nodes
 * @param deletedNodeBytes the size of the deleted node records; the supernodes they alone
 *     referenced are deleted too and not counted
 */
public record StateDiffPruneReport(long nodes, long deletedNodes, long deletedNodeBytes) {}
