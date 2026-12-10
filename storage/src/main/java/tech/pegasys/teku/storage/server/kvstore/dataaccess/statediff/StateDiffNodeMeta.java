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

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

/**
 * The metadata of a node of the state diff DAG, stored by block root apart from its payload and its
 * reference list.
 *
 * @param stateSlot slot of the state this node holds
 * @param stateRoot hash tree root of that state, checked after reconstruction
 * @param level diff level of the node, coarser levels being lower
 * @param parentNodeRoot block root of the node the payload is a diff against, zero for a snapshot
 * @param refsChecksum {@link StateDiffNodeRefs#checksum} of the node's reference list as stored
 */
public record StateDiffNodeMeta(
    UInt64 stateSlot, Bytes32 stateRoot, int level, Bytes32 parentNodeRoot, int refsChecksum) {

  /** Whether the payload is a diff against the schema's default tree: the parent root is zero. */
  public boolean snapshot() {
    return parentNodeRoot.isZero();
  }
}
