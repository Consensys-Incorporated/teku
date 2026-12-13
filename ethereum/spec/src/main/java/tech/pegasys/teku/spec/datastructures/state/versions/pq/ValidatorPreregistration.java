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

import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container4;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema4;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKeySchema;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * A validator's preregistration in the beacon state (EIP-8205), kept until its deposit arrives or
 * it expires.
 */
public class ValidatorPreregistration
    extends Container4<
        ValidatorPreregistration, SszXmssPublicKey, SszBytes32, SszByteVector, SszUInt64> {

  public static class ValidatorPreregistrationSchema
      extends ContainerSchema4<
          ValidatorPreregistration, SszXmssPublicKey, SszBytes32, SszByteVector, SszUInt64> {

    private ValidatorPreregistrationSchema() {
      super(
          "ValidatorPreregistration",
          namedSchema("pubkey", SszXmssPublicKeySchema.INSTANCE),
          namedSchema("withdrawal_credentials", SszPrimitiveSchemas.BYTES32_SCHEMA),
          namedSchema("vrf_root", ValidatorPq.VRF_ROOT_SCHEMA),
          namedSchema("expiry_epoch", SszPrimitiveSchemas.UINT64_SCHEMA));
    }

    @Override
    public ValidatorPreregistration createFromBackingNode(final TreeNode node) {
      return new ValidatorPreregistration(this, node);
    }
  }

  public static final ValidatorPreregistrationSchema SSZ_SCHEMA =
      new ValidatorPreregistrationSchema();

  private ValidatorPreregistration(
      final ValidatorPreregistrationSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public ValidatorPreregistration(
      final XmssPublicKey xmssPublicKey,
      final Bytes32 withdrawalCredentials,
      final Bytes vrfRoot,
      final UInt64 expiryEpoch) {
    super(
        SSZ_SCHEMA,
        new SszXmssPublicKey(xmssPublicKey),
        SszBytes32.of(withdrawalCredentials),
        ValidatorPq.VRF_ROOT_SCHEMA.fromBytes(vrfRoot),
        SszUInt64.of(expiryEpoch));
  }

  public XmssPublicKey getXmssPublicKey() {
    return getField0().getXmssPublicKey();
  }

  public Bytes32 getWithdrawalCredentials() {
    return getField1().get();
  }

  public Bytes getVrfRoot() {
    return getField2().getBytes();
  }

  public UInt64 getExpiryEpoch() {
    return getField3().get();
  }

  @Override
  public ValidatorPreregistrationSchema getSchema() {
    return (ValidatorPreregistrationSchema) super.getSchema();
  }
}
