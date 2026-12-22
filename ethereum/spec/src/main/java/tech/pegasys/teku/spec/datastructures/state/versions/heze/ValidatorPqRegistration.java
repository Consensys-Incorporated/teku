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

package tech.pegasys.teku.spec.datastructures.state.versions.heze;

import static tech.pegasys.teku.spec.constants.PqConstants.XMSS_PUBKEY_SIZE;

import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container5;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt16;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.xmss.XmssPublicKey;

public class ValidatorPqRegistration
    extends Container5<
        ValidatorPqRegistration, SszUInt64, SszByteVector, SszUInt64, SszUInt16, SszUInt64> {

  ValidatorPqRegistration(
      final ValidatorPqRegistrationSchema schema,
      final UInt64 validatorIndex,
      final Bytes pqData,
      final UInt64 targetIndex,
      final int sweepThreshold,
      final UInt64 slot) {
    super(
        schema,
        SszUInt64.of(validatorIndex),
        SszByteVector.fromBytes(pqData),
        SszUInt64.of(targetIndex),
        SszUInt16.of(sweepThreshold),
        SszUInt64.of(slot));
  }

  ValidatorPqRegistration(final ValidatorPqRegistrationSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public UInt64 getValidatorIndex() {
    return getField0().get();
  }

  /** A 40-byte XMSS public key and 40 bytes of VRF data, or all zeros for a consolidation. */
  public Bytes getPqData() {
    return getField1().getBytes();
  }

  /** The XMSS public key of {@link #getPqData()}. */
  public XmssPublicKey getXmssPublicKey() {
    return XmssPublicKey.fromBytes(getPqData().slice(0, XMSS_PUBKEY_SIZE));
  }

  public UInt64 getTargetIndex() {
    return getField2().get();
  }

  public int getSweepThreshold() {
    return getField3().get();
  }

  public UInt64 getSlot() {
    return getField4().get();
  }

  public boolean isSelfRegistration() {
    return getTargetIndex().equals(getValidatorIndex());
  }

  @Override
  public ValidatorPqRegistrationSchema getSchema() {
    return (ValidatorPqRegistrationSchema) super.getSchema();
  }
}
