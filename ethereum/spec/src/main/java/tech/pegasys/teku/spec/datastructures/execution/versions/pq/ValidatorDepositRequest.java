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
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container5;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema5;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKeySchema;
import tech.pegasys.teku.xmss.XmssPublicKey;

/** A deposit for a validator through the EIP-8394 deposit contract. */
public class ValidatorDepositRequest
    extends Container5<
        ValidatorDepositRequest,
        SszXmssPublicKey,
        SszByteVector,
        SszByteVector,
        SszUInt64,
        SszUInt64> {

  /** The spec's {@code ValidatorDepositRequest} container. */
  public static class ValidatorDepositRequestSchema
      extends ContainerSchema5<
          ValidatorDepositRequest,
          SszXmssPublicKey,
          SszByteVector,
          SszByteVector,
          SszUInt64,
          SszUInt64> {

    private ValidatorDepositRequestSchema() {
      super(
          "ValidatorDepositRequest",
          namedSchema("pubkey", SszXmssPublicKeySchema.INSTANCE),
          namedSchema("vrf_root", ValidatorPq.VRF_ROOT_SCHEMA),
          namedSchema("execution_address", SszByteVectorSchema.create(Eth1Address.SIZE)),
          namedSchema("max_effective_balance", SszPrimitiveSchemas.UINT64_SCHEMA),
          namedSchema("amount", SszPrimitiveSchemas.UINT64_SCHEMA));
    }

    @Override
    public ValidatorDepositRequest createFromBackingNode(final TreeNode node) {
      return new ValidatorDepositRequest(this, node);
    }
  }

  public static final ValidatorDepositRequestSchema SSZ_SCHEMA =
      new ValidatorDepositRequestSchema();

  public static final byte REQUEST_TYPE = 0x7;
  public static final Bytes REQUEST_TYPE_PREFIX = Bytes.of(REQUEST_TYPE);

  public ValidatorDepositRequest(
      final XmssPublicKey pubkey,
      final Bytes vrfRoot,
      final Eth1Address executionAddress,
      final UInt64 maxEffectiveBalance,
      final UInt64 amount) {
    super(
        SSZ_SCHEMA,
        new SszXmssPublicKey(pubkey),
        ValidatorPq.VRF_ROOT_SCHEMA.fromBytes(vrfRoot),
        SszByteVector.fromBytes(executionAddress.getWrappedBytes()),
        SszUInt64.of(maxEffectiveBalance),
        SszUInt64.of(amount));
  }

  private ValidatorDepositRequest(
      final ValidatorDepositRequestSchema schema, final TreeNode backingNode) {
    super(schema, backingNode);
  }

  public XmssPublicKey getPubkey() {
    return getField0().getXmssPublicKey();
  }

  public Bytes getVrfRoot() {
    return getField1().getBytes();
  }

  public Eth1Address getExecutionAddress() {
    return Eth1Address.fromBytes(getField2().getBytes());
  }

  public UInt64 getMaxEffectiveBalance() {
    return getField3().get();
  }

  public UInt64 getAmount() {
    return getField4().get();
  }

  @Override
  public ValidatorDepositRequestSchema getSchema() {
    return (ValidatorDepositRequestSchema) super.getSchema();
  }
}
