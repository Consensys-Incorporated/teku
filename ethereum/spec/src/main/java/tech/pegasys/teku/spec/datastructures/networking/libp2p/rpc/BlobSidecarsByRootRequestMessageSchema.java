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

package tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc;

import tech.pegasys.teku.infrastructure.ssz.schema.impl.AbstractSszListSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.config.SpecConfigDeneb;

public class BlobSidecarsByRootRequestMessageSchema
    extends AbstractSszListSchema<BlobIdentifier, BlobSidecarsByRootRequestMessage> {

  // Bounded at the spec limit of the config's milestone (MAX_REQUEST_BLOB_SIDECARS, or
  // MAX_REQUEST_BLOB_SIDECARS_ELECTRA from Electra) so an oversized request fails the length check
  // before it is buffered and decoded. The limit of the current fork is still validated in the RPC
  // handler, since a single schema serves the v1 protocol across forks.
  public BlobSidecarsByRootRequestMessageSchema(final SpecConfigDeneb specConfigDeneb) {
    super(BlobIdentifier.SSZ_SCHEMA, specConfigDeneb.getMaxRequestBlobSidecars());
  }

  @Override
  public BlobSidecarsByRootRequestMessage createFromBackingNode(final TreeNode node) {
    return new BlobSidecarsByRootRequestMessage(this, node);
  }
}
