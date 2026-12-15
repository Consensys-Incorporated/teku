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
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container3;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema3;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKeySchema;

/**
 * Heze's request to register a builder's post-quantum material (EIP-8483): 40 bytes, enough for a
 * new public key. Its SSZ serialization is the 108-byte record of the builder predeploy contract.
 * Teku's Heze does not take it yet; PQ's {@code ExecutionRequests} carries it.
 */
public class BuilderPqRegistrationRequest
    extends Container3<BuilderPqRegistrationRequest, SszByteVector, SszPublicKey, SszByteVector> {

  public static final byte REQUEST_TYPE = 0x6;
  public static final Bytes REQUEST_TYPE_PREFIX = Bytes.of(REQUEST_TYPE);
  public static final int PQ_DATA_SIZE = 40;

  public static class BuilderPqRegistrationRequestSchema
      extends ContainerSchema3<
          BuilderPqRegistrationRequest, SszByteVector, SszPublicKey, SszByteVector> {

    private BuilderPqRegistrationRequestSchema() {
      super(
          "BuilderPQRegistrationRequest",
          namedSchema("source_address", SszByteVectorSchema.create(Bytes20.SIZE)),
          namedSchema("builder_pubkey", SszPublicKeySchema.INSTANCE),
          namedSchema("pq_data", SszByteVectorSchema.create(PQ_DATA_SIZE)));
    }

    @Override
    public BuilderPqRegistrationRequest createFromBackingNode(final TreeNode node) {
      return new BuilderPqRegistrationRequest(this, node);
    }
  }

  public static final BuilderPqRegistrationRequestSchema SSZ_SCHEMA =
      new BuilderPqRegistrationRequestSchema();

  private BuilderPqRegistrationRequest(
      final BuilderPqRegistrationRequestSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public BuilderPqRegistrationRequest(
      final Bytes20 sourceAddress, final BLSPublicKey pubkey, final Bytes pqData) {
    super(
        SSZ_SCHEMA,
        SszByteVector.fromBytes(sourceAddress.getWrappedBytes()),
        new SszPublicKey(pubkey),
        SszByteVectorSchema.create(PQ_DATA_SIZE).fromBytes(pqData));
  }

  public Bytes20 getSourceAddress() {
    return new Bytes20(getField0().getBytes());
  }

  public BLSPublicKey getBuilderPubkey() {
    return getField1().getBLSPublicKey();
  }

  public Bytes getPqData() {
    return getField2().getBytes();
  }

  @Override
  public BuilderPqRegistrationRequestSchema getSchema() {
    return (BuilderPqRegistrationRequestSchema) super.getSchema();
  }
}
