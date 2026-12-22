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
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container11;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema11;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBit;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszByte;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.schema.ProgressiveSchemaUtils;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.ByteUtil;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.constants.PqConstants;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.ValidatorFields;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszXmssPublicKeySchema;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Izar's validator: a progressive container keyed by a leanXMSS public key and the root of its VRF
 * tree (EIP-8530). It has no BLS key and no withdrawal credentials: it pays to {@code
 * execution_address} and is swept above {@code max_effective_balance} (EIP-8148).
 */
public class ValidatorPq
    extends Container11<
        ValidatorPq,
        SszByte,
        SszXmssPublicKey,
        SszByteVector,
        SszByteVector,
        SszUInt64,
        SszUInt64,
        SszBit,
        SszUInt64,
        SszUInt64,
        SszUInt64,
        SszUInt64>
    implements Validator {

  public static final String VERSION_FIELD_NAME = "version";
  public static final String VRF_ROOT_FIELD_NAME = "vrf_root";
  public static final String EXECUTION_ADDRESS_FIELD_NAME = "execution_address";
  public static final String MAX_EFFECTIVE_BALANCE_FIELD_NAME = "max_effective_balance";

  private static final int MAX_EFFECTIVE_BALANCE_INDEX = 4;
  private static final int EFFECTIVE_BALANCE_INDEX = 5;
  private static final int SLASHED_INDEX = 6;
  private static final int ACTIVATION_ELIGIBILITY_EPOCH_INDEX = 7;
  private static final int ACTIVATION_EPOCH_INDEX = 8;
  private static final int EXIT_EPOCH_INDEX = 9;
  private static final int WITHDRAWABLE_EPOCH_INDEX = 10;

  /** The spec's {@code VRFRoot}: {@code Bytes40}. */
  public static final SszByteVectorSchema<SszByteVector> VRF_ROOT_SCHEMA =
      SszByteVectorSchema.create(PqConstants.VRF_NODE_SIZE);

  private static final SszByteVectorSchema<SszByteVector> EXECUTION_ADDRESS_SCHEMA =
      SszByteVectorSchema.create(Bytes20.SIZE);

  public static class ValidatorPqSchema
      extends ContainerSchema11<
          ValidatorPq,
          SszByte,
          SszXmssPublicKey,
          SszByteVector,
          SszByteVector,
          SszUInt64,
          SszUInt64,
          SszBit,
          SszUInt64,
          SszUInt64,
          SszUInt64,
          SszUInt64> {

    private ValidatorPqSchema() {
      super(
          "ValidatorPq",
          ProgressiveSchemaUtils.allActive(11),
          namedSchema(VERSION_FIELD_NAME, SszPrimitiveSchemas.UINT8_SCHEMA),
          namedSchema(ValidatorFields.PUBKEY, SszXmssPublicKeySchema.INSTANCE),
          namedSchema(VRF_ROOT_FIELD_NAME, VRF_ROOT_SCHEMA),
          namedSchema(EXECUTION_ADDRESS_FIELD_NAME, EXECUTION_ADDRESS_SCHEMA),
          namedSchema(MAX_EFFECTIVE_BALANCE_FIELD_NAME, SszPrimitiveSchemas.UINT64_SCHEMA),
          namedSchema(ValidatorFields.EFFECTIVE_BALANCE, SszPrimitiveSchemas.UINT64_SCHEMA),
          namedSchema(ValidatorFields.SLASHED, SszPrimitiveSchemas.BIT_SCHEMA),
          namedSchema(
              ValidatorFields.ACTIVATION_ELIGIBILITY_EPOCH, SszPrimitiveSchemas.UINT64_SCHEMA),
          namedSchema(ValidatorFields.ACTIVATION_EPOCH, SszPrimitiveSchemas.UINT64_SCHEMA),
          namedSchema(ValidatorFields.EXIT_EPOCH, SszPrimitiveSchemas.UINT64_SCHEMA),
          namedSchema(ValidatorFields.WITHDRAWABLE_EPOCH, SszPrimitiveSchemas.UINT64_SCHEMA));
    }

    @Override
    public ValidatorPq createFromBackingNode(final TreeNode node) {
      return new ValidatorPq(this, node);
    }
  }

  public static final ValidatorPqSchema SSZ_SCHEMA = new ValidatorPqSchema();

  private ValidatorPq(final ValidatorPqSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public ValidatorPq(
      final int version,
      final XmssPublicKey xmssPublicKey,
      final Bytes vrfRoot,
      final Eth1Address executionAddress,
      final UInt64 maxEffectiveBalance,
      final UInt64 effectiveBalance,
      final boolean slashed,
      final UInt64 activationEligibilityEpoch,
      final UInt64 activationEpoch,
      final UInt64 exitEpoch,
      final UInt64 withdrawableEpoch) {
    super(
        SSZ_SCHEMA,
        SszByte.asUInt8(version),
        new SszXmssPublicKey(xmssPublicKey),
        VRF_ROOT_SCHEMA.fromBytes(vrfRoot),
        EXECUTION_ADDRESS_SCHEMA.fromBytes(executionAddress.getWrappedBytes()),
        SszUInt64.of(maxEffectiveBalance),
        SszUInt64.of(effectiveBalance),
        SszBit.of(slashed),
        SszUInt64.of(activationEligibilityEpoch),
        SszUInt64.of(activationEpoch),
        SszUInt64.of(exitEpoch),
        SszUInt64.of(withdrawableEpoch));
  }

  public int getVersion() {
    return ByteUtil.toUnsignedInt(getField0().get());
  }

  @Override
  public XmssPublicKey getXmssPublicKey() {
    return getField1().getXmssPublicKey();
  }

  @Override
  public Bytes getVrfRoot() {
    return getField2().getBytes();
  }

  @Override
  public Eth1Address getExecutionAddress() {
    return Eth1Address.fromBytes(getField3().getBytes());
  }

  @Override
  public UInt64 getMaxEffectiveBalance() {
    return getField4().get();
  }

  /** An Izar validator has no BLS key. */
  @Override
  public Bytes48 getPubkeyBytes() {
    throw new UnsupportedOperationException("An Izar validator has no BLS public key");
  }

  /** An Izar validator has no BLS key. */
  @Override
  public BLSPublicKey getPublicKey() {
    throw new UnsupportedOperationException("An Izar validator has no BLS public key");
  }

  /** An Izar validator has an execution address instead. */
  @Override
  public Bytes32 getWithdrawalCredentials() {
    throw new UnsupportedOperationException("An Izar validator has no withdrawal credentials");
  }

  @Override
  public UInt64 getEffectiveBalance() {
    return getField5().get();
  }

  @Override
  public boolean isSlashed() {
    return getField6().get();
  }

  @Override
  public UInt64 getActivationEligibilityEpoch() {
    return getField7().get();
  }

  @Override
  public UInt64 getActivationEpoch() {
    return getField8().get();
  }

  @Override
  public UInt64 getExitEpoch() {
    return getField9().get();
  }

  @Override
  public UInt64 getWithdrawableEpoch() {
    return getField10().get();
  }

  @Override
  public ValidatorPq withMaxEffectiveBalance(final UInt64 maxEffectiveBalance) {
    return with(MAX_EFFECTIVE_BALANCE_INDEX, SszUInt64.of(maxEffectiveBalance));
  }

  @Override
  public ValidatorPq withEffectiveBalance(final UInt64 effectiveBalance) {
    return with(EFFECTIVE_BALANCE_INDEX, SszUInt64.of(effectiveBalance));
  }

  @Override
  public ValidatorPq withSlashed(final boolean slashed) {
    return with(SLASHED_INDEX, SszBit.of(slashed));
  }

  @Override
  public ValidatorPq withActivationEligibilityEpoch(final UInt64 activationEligibilityEpoch) {
    return with(ACTIVATION_ELIGIBILITY_EPOCH_INDEX, SszUInt64.of(activationEligibilityEpoch));
  }

  @Override
  public ValidatorPq withActivationEpoch(final UInt64 activationEpoch) {
    return with(ACTIVATION_EPOCH_INDEX, SszUInt64.of(activationEpoch));
  }

  @Override
  public ValidatorPq withExitEpoch(final UInt64 exitEpoch) {
    return with(EXIT_EPOCH_INDEX, SszUInt64.of(exitEpoch));
  }

  @Override
  public ValidatorPq withWithdrawableEpoch(final UInt64 withdrawableEpoch) {
    return with(WITHDRAWABLE_EPOCH_INDEX, SszUInt64.of(withdrawableEpoch));
  }

  /** An Izar validator has an execution address instead. */
  @Override
  public ValidatorPq withWithdrawalCredentials(final Bytes32 withdrawalCredentials) {
    throw new UnsupportedOperationException("An Izar validator has no withdrawal credentials");
  }

  private ValidatorPq with(final int index, final SszData value) {
    return getSchema()
        .createFromBackingNode(
            getBackingNode()
                .updated(getSchema().getChildGeneralizedIndex(index), value.getBackingNode()));
  }

  @Override
  public ValidatorPqSchema getSchema() {
    return (ValidatorPqSchema) super.getSchema();
  }
}
