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
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container3;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKeySchema;
import tech.pegasys.teku.xmss.XmssPublicKey;

/** An execution layer request to preregister a validator's keys (EIP-8205). */
public class ValidatorPreregistrationRequest
    extends Container3<
        ValidatorPreregistrationRequest, SszXmssPublicKey, SszBytes32, SszByteVector> {

  public static final byte REQUEST_TYPE = 0x7;
  public static final Bytes REQUEST_TYPE_PREFIX = Bytes.of(REQUEST_TYPE);

  public static class ValidatorPreregistrationRequestSchema
      extends ContainerSchema3<
          ValidatorPreregistrationRequest, SszXmssPublicKey, SszBytes32, SszByteVector> {

    private ValidatorPreregistrationRequestSchema() {
      super(
          "ValidatorPreregistrationRequest",
          namedSchema("pubkey", SszXmssPublicKeySchema.INSTANCE),
          namedSchema("withdrawal_credentials", SszPrimitiveSchemas.BYTES32_SCHEMA),
          namedSchema("vrf_root", ValidatorPq.VRF_ROOT_SCHEMA));
    }

    @Override
    public ValidatorPreregistrationRequest createFromBackingNode(final TreeNode node) {
      return new ValidatorPreregistrationRequest(this, node);
    }
  }

  public static final ValidatorPreregistrationRequestSchema SSZ_SCHEMA =
      new ValidatorPreregistrationRequestSchema();

  private ValidatorPreregistrationRequest(
      final ValidatorPreregistrationRequestSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public ValidatorPreregistrationRequest(
      final XmssPublicKey xmssPublicKey, final Bytes32 withdrawalCredentials, final Bytes vrfRoot) {
    super(
        SSZ_SCHEMA,
        new SszXmssPublicKey(xmssPublicKey),
        SszBytes32.of(withdrawalCredentials),
        ValidatorPq.VRF_ROOT_SCHEMA.fromBytes(vrfRoot));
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

  @Override
  public ValidatorPreregistrationRequestSchema getSchema() {
    return (ValidatorPreregistrationRequestSchema) super.getSchema();
  }
}
