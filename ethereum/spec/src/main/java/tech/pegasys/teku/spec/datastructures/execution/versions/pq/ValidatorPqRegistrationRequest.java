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

import java.nio.ByteOrder;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.json.types.DeserializableTypeDefinition;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container4;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema4;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.impl.SszByteVectorSchemaImpl;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKeySchema;

/**
 * Heze's request to register a validator's post-quantum material (EIP-8483): 80 bytes, enough for a
 * new public key and a RANDAO commitment, and the sweep threshold it asks for, in increments. Its
 * SSZ serialization is the 150-byte record of the validator predeploy contract. Teku's Heze does
 * not take it yet; Izar's {@code ExecutionRequests} carries it.
 */
public class ValidatorPqRegistrationRequest
    extends Container4<
        ValidatorPqRegistrationRequest, SszByteVector, SszPublicKey, SszByteVector, SszByteVector> {

  public static final byte REQUEST_TYPE = 0x5;
  public static final Bytes REQUEST_TYPE_PREFIX = Bytes.of(REQUEST_TYPE);
  public static final int PQ_DATA_SIZE = 80;

  private static final SszByteVectorSchema<SszByteVector> UINT16_SCHEMA = new Uint16Schema();

  /** The spec's {@code Uint16}: two little-endian bytes, a decimal number in JSON. */
  private static class Uint16Schema extends SszByteVectorSchemaImpl<SszByteVector> {
    private Uint16Schema() {
      super(Short.BYTES);
    }

    @Override
    public DeserializableTypeDefinition<SszByteVector> getJsonTypeDefinition() {
      return DeserializableTypeDefinition.string(SszByteVector.class)
          .formatter(value -> Integer.toString(value.getBytes().toInt(ByteOrder.LITTLE_ENDIAN)))
          .parser(
              value ->
                  fromBytes(
                      Bytes.ofUnsignedShort(Integer.parseInt(value), ByteOrder.LITTLE_ENDIAN)))
          .format("uint16")
          .build();
    }
  }

  public static class ValidatorPqRegistrationRequestSchema
      extends ContainerSchema4<
          ValidatorPqRegistrationRequest,
          SszByteVector,
          SszPublicKey,
          SszByteVector,
          SszByteVector> {

    private ValidatorPqRegistrationRequestSchema() {
      super(
          "ValidatorPQRegistrationRequest",
          namedSchema("source_address", SszByteVectorSchema.create(Bytes20.SIZE)),
          namedSchema("validator_pubkey", SszPublicKeySchema.INSTANCE),
          namedSchema("pq_data", SszByteVectorSchema.create(PQ_DATA_SIZE)),
          namedSchema("sweep_threshold", UINT16_SCHEMA));
    }

    @Override
    public ValidatorPqRegistrationRequest createFromBackingNode(final TreeNode node) {
      return new ValidatorPqRegistrationRequest(this, node);
    }
  }

  public static final ValidatorPqRegistrationRequestSchema SSZ_SCHEMA =
      new ValidatorPqRegistrationRequestSchema();

  private ValidatorPqRegistrationRequest(
      final ValidatorPqRegistrationRequestSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public ValidatorPqRegistrationRequest(
      final Bytes20 sourceAddress,
      final BLSPublicKey pubkey,
      final Bytes pqData,
      final int sweepThreshold) {
    super(
        SSZ_SCHEMA,
        SszByteVector.fromBytes(sourceAddress.getWrappedBytes()),
        new SszPublicKey(pubkey),
        SszByteVectorSchema.create(PQ_DATA_SIZE).fromBytes(pqData),
        UINT16_SCHEMA.fromBytes(Bytes.ofUnsignedShort(sweepThreshold, ByteOrder.LITTLE_ENDIAN)));
  }

  public Bytes20 getSourceAddress() {
    return new Bytes20(getField0().getBytes());
  }

  public BLSPublicKey getValidatorPubkey() {
    return getField1().getBLSPublicKey();
  }

  public Bytes getPqData() {
    return getField2().getBytes();
  }

  /** The sweep threshold asked for, in EFFECTIVE_BALANCE_INCREMENTs. */
  public int getSweepThreshold() {
    return getField3().getBytes().toInt(ByteOrder.LITTLE_ENDIAN);
  }

  @Override
  public ValidatorPqRegistrationRequestSchema getSchema() {
    return (ValidatorPqRegistrationRequestSchema) super.getSchema();
  }
}
