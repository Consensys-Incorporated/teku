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
import tech.pegasys.teku.infrastructure.ssz.containers.Container3;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKeySchema;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Izar's {@code BuilderDepositRequest}: a deposit for a builder through the EIP-8394 deposit
 * contract.
 */
public class BuilderDepositRequestPq
    extends Container3<BuilderDepositRequestPq, SszXmssPublicKey, SszByteVector, SszUInt64> {

  /** The spec's {@code BuilderDepositRequest} container. */
  public static class BuilderDepositRequestPqSchema
      extends ContainerSchema3<
          BuilderDepositRequestPq, SszXmssPublicKey, SszByteVector, SszUInt64> {

    private BuilderDepositRequestPqSchema() {
      super(
          "BuilderDepositRequestPq",
          namedSchema("pubkey", SszXmssPublicKeySchema.INSTANCE),
          namedSchema("execution_address", SszByteVectorSchema.create(Eth1Address.SIZE)),
          namedSchema("amount", SszPrimitiveSchemas.UINT64_SCHEMA));
    }

    @Override
    public BuilderDepositRequestPq createFromBackingNode(final TreeNode node) {
      return new BuilderDepositRequestPq(this, node);
    }
  }

  public static final BuilderDepositRequestPqSchema SSZ_SCHEMA =
      new BuilderDepositRequestPqSchema();

  public static final byte REQUEST_TYPE = 0x8;
  public static final Bytes REQUEST_TYPE_PREFIX = Bytes.of(REQUEST_TYPE);

  public BuilderDepositRequestPq(
      final XmssPublicKey pubkey, final Eth1Address executionAddress, final UInt64 amount) {
    super(
        SSZ_SCHEMA,
        new SszXmssPublicKey(pubkey),
        SszByteVector.fromBytes(executionAddress.getWrappedBytes()),
        SszUInt64.of(amount));
  }

  private BuilderDepositRequestPq(
      final BuilderDepositRequestPqSchema schema, final TreeNode backingNode) {
    super(schema, backingNode);
  }

  public XmssPublicKey getPubkey() {
    return getField0().getXmssPublicKey();
  }

  public Eth1Address getExecutionAddress() {
    return Eth1Address.fromBytes(getField1().getBytes());
  }

  public UInt64 getAmount() {
    return getField2().get();
  }

  @Override
  public BuilderDepositRequestPqSchema getSchema() {
    return (BuilderDepositRequestPqSchema) super.getSchema();
  }
}
