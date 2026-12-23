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
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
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

/** An execution layer request to set a validator's sweep threshold (EIP-8148). */
public class SetSweepThresholdRequest
    extends Container3<SetSweepThresholdRequest, SszByteVector, SszXmssPublicKey, SszUInt64> {

  public static final byte REQUEST_TYPE = 0x8;
  public static final Bytes REQUEST_TYPE_PREFIX = Bytes.of(REQUEST_TYPE);

  public static class SetSweepThresholdRequestSchema
      extends ContainerSchema3<
          SetSweepThresholdRequest, SszByteVector, SszXmssPublicKey, SszUInt64> {

    private SetSweepThresholdRequestSchema() {
      super(
          "SetSweepThresholdRequest",
          namedSchema("source_address", SszByteVectorSchema.create(Bytes20.SIZE)),
          namedSchema("validator_pubkey", SszXmssPublicKeySchema.INSTANCE),
          namedSchema("threshold", SszPrimitiveSchemas.UINT64_SCHEMA));
    }

    @Override
    public SetSweepThresholdRequest createFromBackingNode(final TreeNode node) {
      return new SetSweepThresholdRequest(this, node);
    }
  }

  public static final SetSweepThresholdRequestSchema SSZ_SCHEMA =
      new SetSweepThresholdRequestSchema();

  private SetSweepThresholdRequest(
      final SetSweepThresholdRequestSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public SetSweepThresholdRequest(
      final Bytes20 sourceAddress, final XmssPublicKey validatorPubkey, final UInt64 threshold) {
    super(
        SSZ_SCHEMA,
        SszByteVector.fromBytes(sourceAddress.getWrappedBytes()),
        new SszXmssPublicKey(validatorPubkey),
        SszUInt64.of(threshold));
  }

  public Bytes20 getSourceAddress() {
    return new Bytes20(getField0().getBytes());
  }

  public XmssPublicKey getValidatorPubkey() {
    return getField1().getXmssPublicKey();
  }

  public UInt64 getThreshold() {
    return getField2().get();
  }

  @Override
  public SetSweepThresholdRequestSchema getSchema() {
    return (SetSweepThresholdRequestSchema) super.getSchema();
  }
}
