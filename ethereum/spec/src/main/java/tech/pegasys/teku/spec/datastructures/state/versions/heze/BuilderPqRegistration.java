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

import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.Container3;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKey;

public class BuilderPqRegistration
    extends Container3<BuilderPqRegistration, SszPublicKey, SszByteVector, SszUInt64> {

  BuilderPqRegistration(
      final BuilderPqRegistrationSchema schema,
      final BLSPublicKey builderPubkey,
      final Bytes pqData,
      final UInt64 slot) {
    super(
        schema,
        new SszPublicKey(builderPubkey),
        SszByteVector.fromBytes(pqData),
        SszUInt64.of(slot));
  }

  BuilderPqRegistration(final BuilderPqRegistrationSchema type, final TreeNode backingNode) {
    super(type, backingNode);
  }

  public BLSPublicKey getBuilderPubkey() {
    return getField0().getBLSPublicKey();
  }

  /** The builder's 40-byte XMSS public key. */
  public Bytes getPqData() {
    return getField1().getBytes();
  }

  public UInt64 getSlot() {
    return getField2().get();
  }

  @Override
  public BuilderPqRegistrationSchema getSchema() {
    return (BuilderPqRegistrationSchema) super.getSchema();
  }
}
