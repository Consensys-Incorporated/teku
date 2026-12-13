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

package tech.pegasys.teku.spec.datastructures.state.versions.pq;

import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.containers.Container3;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKeySchema;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * A builder's preregistration in the beacon state (EIP-8205), kept until its deposit arrives or it
 * expires.
 */
public class BuilderPreregistration
    extends Container3<BuilderPreregistration, SszXmssPublicKey, SszBytes32, SszUInt64> {

  public static class BuilderPreregistrationSchema
      extends ContainerSchema3<BuilderPreregistration, SszXmssPublicKey, SszBytes32, SszUInt64> {

    private BuilderPreregistrationSchema() {
      super(
          "BuilderPreregistration",
          namedSchema("pubkey", SszXmssPublicKeySchema.INSTANCE),
          namedSchema("withdrawal_credentials", SszPrimitiveSchemas.BYTES32_SCHEMA),
          namedSchema("expiry_epoch", SszPrimitiveSchemas.UINT64_SCHEMA));
    }

    @Override
    public BuilderPreregistration createFromBackingNode(final TreeNode node) {
      return new BuilderPreregistration(this, node);
    }
  }

  public static final BuilderPreregistrationSchema SSZ_SCHEMA = new BuilderPreregistrationSchema();

  private BuilderPreregistration(
      final BuilderPreregistrationSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public BuilderPreregistration(
      final XmssPublicKey xmssPublicKey,
      final Bytes32 withdrawalCredentials,
      final UInt64 expiryEpoch) {
    super(
        SSZ_SCHEMA,
        new SszXmssPublicKey(xmssPublicKey),
        SszBytes32.of(withdrawalCredentials),
        SszUInt64.of(expiryEpoch));
  }

  public XmssPublicKey getXmssPublicKey() {
    return getField0().getXmssPublicKey();
  }

  public Bytes32 getWithdrawalCredentials() {
    return getField1().get();
  }

  public UInt64 getExpiryEpoch() {
    return getField2().get();
  }

  @Override
  public BuilderPreregistrationSchema getSchema() {
    return (BuilderPreregistrationSchema) super.getSchema();
  }
}
