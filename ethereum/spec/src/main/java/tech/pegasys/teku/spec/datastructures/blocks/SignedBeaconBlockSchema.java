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

package tech.pegasys.teku.spec.datastructures.blocks;

import static com.google.common.base.Preconditions.checkState;

import it.unimi.dsi.fastutil.longs.LongList;
import java.util.OptionalLong;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema2;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.GIndexUtil;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.datastructures.type.SszSignatureSchema;
import tech.pegasys.teku.spec.datastructures.type.SszSignatures;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignature;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.xmss.XmssSignature;

public class SignedBeaconBlockSchema
    extends ContainerSchema2<SignedBeaconBlock, BeaconBlock, SszByteVector>
    implements SignedBlockContainerSchema<SignedBeaconBlock> {

  private final OptionalLong networkSszLengthBytesUpperBound;

  public SignedBeaconBlockSchema(
      final BeaconBlockSchema beaconBlockSchema, final String containerName) {
    this(beaconBlockSchema, containerName, OptionalLong.empty());
  }

  public SignedBeaconBlockSchema(
      final BeaconBlockSchema beaconBlockSchema,
      final String containerName,
      final OptionalLong networkSszLengthBytesUpperBound) {
    this(
        beaconBlockSchema,
        containerName,
        SszSignatureSchema.INSTANCE,
        networkSszLengthBytesUpperBound);
  }

  /** For a fork whose blocks are signed with leanXMSS, such as PQ. */
  public SignedBeaconBlockSchema(
      final BeaconBlockSchema beaconBlockSchema,
      final String containerName,
      final SszByteVectorSchema<?> signatureSchema,
      final OptionalLong networkSszLengthBytesUpperBound) {
    super(
        containerName,
        namedSchema(SignedBeaconBlockFields.MESSAGE, beaconBlockSchema),
        namedSchema(
            SignedBeaconBlockFields.SIGNATURE,
            SszSignatures.asSignatureFieldSchema(signatureSchema)));
    this.networkSszLengthBytesUpperBound = networkSszLengthBytesUpperBound;
    validateNetworkSszLengthBytesUpperBound();
  }

  @Override
  public OptionalLong getNetworkSszLengthBytesUpperBound() {
    return networkSszLengthBytesUpperBound;
  }

  public SignedBeaconBlock create(final BeaconBlock message, final BLSSignature signature) {
    checkState(!isXmssSigned(), "%s takes a leanXMSS signature", getContainerName());
    return new SignedBeaconBlock(this, message, signature);
  }

  /** A block signed with leanXMSS, for a schema that takes one. */
  public SignedBeaconBlock create(final BeaconBlock message, final XmssSignature signature) {
    checkState(isXmssSigned(), "%s takes a BLS signature", getContainerName());
    return new SignedBeaconBlock(this, message, new SszXmssSignature(signature));
  }

  /**
   * A block with the empty signature of this schema's kind, as a genesis or anchor block has: the
   * spec never signs them.
   */
  public SignedBeaconBlock createWithEmptySignature(final BeaconBlock message) {
    return isXmssSigned()
        ? create(message, XmssSignature.empty())
        : create(message, BLSSignature.empty());
  }

  public boolean isXmssSigned() {
    return getChildSchema(getFieldIndex(SignedBeaconBlockFields.SIGNATURE))
        instanceof SszXmssSignatureSchema;
  }

  @Override
  public SignedBeaconBlock createFromBackingNode(final TreeNode node) {
    return new SignedBeaconBlock(this, node);
  }

  public LongList getBlindedNodeGeneralizedIndices() {
    return GIndexUtil.gIdxComposeAll(
        getChildGeneralizedIndex(getFieldIndex(SignedBeaconBlockFields.MESSAGE)),
        getBlockSchema().getBlindedNodeGeneralizedIndices());
  }

  public BeaconBlockSchema getBlockSchema() {
    return (BeaconBlockSchema) getChildSchema(getFieldIndex(SignedBeaconBlockFields.MESSAGE));
  }
}
