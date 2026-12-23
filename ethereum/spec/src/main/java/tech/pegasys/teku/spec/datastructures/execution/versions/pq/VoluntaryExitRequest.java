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

package tech.pegasys.teku.spec.datastructures.execution.versions.pq;

import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.ssz.containers.Container1;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema1;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKeySchema;
import tech.pegasys.teku.xmss.XmssPublicKey;

/** An execution layer request to exit the validator with this key (EIP-8531). */
public class VoluntaryExitRequest extends Container1<VoluntaryExitRequest, SszXmssPublicKey> {

  public static final byte REQUEST_TYPE = 0x7;
  public static final Bytes REQUEST_TYPE_PREFIX = Bytes.of(REQUEST_TYPE);

  public static class VoluntaryExitRequestSchema
      extends ContainerSchema1<VoluntaryExitRequest, SszXmssPublicKey> {

    private VoluntaryExitRequestSchema() {
      super("VoluntaryExitRequest", namedSchema("pubkey", SszXmssPublicKeySchema.INSTANCE));
    }

    @Override
    public VoluntaryExitRequest createFromBackingNode(final TreeNode node) {
      return new VoluntaryExitRequest(this, node);
    }
  }

  public static final VoluntaryExitRequestSchema SSZ_SCHEMA = new VoluntaryExitRequestSchema();

  private VoluntaryExitRequest(final VoluntaryExitRequestSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public VoluntaryExitRequest(final XmssPublicKey xmssPublicKey) {
    super(SSZ_SCHEMA, new SszXmssPublicKey(xmssPublicKey));
  }

  public XmssPublicKey getXmssPublicKey() {
    return getField0().getXmssPublicKey();
  }

  @Override
  public VoluntaryExitRequestSchema getSchema() {
    return (VoluntaryExitRequestSchema) super.getSchema();
  }
}
