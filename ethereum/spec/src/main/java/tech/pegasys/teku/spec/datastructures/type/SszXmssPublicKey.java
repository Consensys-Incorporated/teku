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

package tech.pegasys.teku.spec.datastructures.type;

import com.google.common.base.Supplier;
import com.google.common.base.Suppliers;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.ssz.collections.impl.SszByteVectorImpl;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.xmss.XmssPublicKey;

/** A leanXMSS public key, the spec's `XMSSPubkey`: `Bytes40`. */
public class SszXmssPublicKey extends SszByteVectorImpl {

  private final Supplier<XmssPublicKey> publicKey;

  public SszXmssPublicKey(final XmssPublicKey publicKey) {
    super(SszXmssPublicKeySchema.INSTANCE, publicKey.toBytes());
    this.publicKey = () -> publicKey;
  }

  public SszXmssPublicKey(final Bytes publicKeyBytes) {
    this(XmssPublicKey.fromBytes(publicKeyBytes));
  }

  SszXmssPublicKey(final TreeNode backingNode) {
    super(SszXmssPublicKeySchema.INSTANCE, backingNode);
    this.publicKey = Suppliers.memoize(() -> XmssPublicKey.fromBytes(getBytes()));
  }

  public XmssPublicKey getXmssPublicKey() {
    return publicKey.get();
  }

  @Override
  public SszXmssPublicKeySchema getSchema() {
    return (SszXmssPublicKeySchema) super.getSchema();
  }
}
