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

import java.util.List;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.collections.SszByteVector;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszByteVectorSchema;
import tech.pegasys.teku.xmss.XmssSignature;

/** A signature field that holds a BLS signature or, from PQ, a leanXMSS one, as its schema says. */
public final class SszSignatures {

  private SszSignatures() {}

  /** The signature schema, typed as the field. */
  @SuppressWarnings("unchecked")
  public static SszSchema<SszByteVector> asSignatureFieldSchema(
      final SszByteVectorSchema<?> signatureSchema) {
    return (SszSchema<SszByteVector>) (SszSchema<?>) signatureSchema;
  }

  /**
   * The spec's {@code XMSSSignatures}: a progressive list of leanXMSS signatures, one per
   * participant of an attestation.
   */
  public static SszProgressiveListSchema<SszXmssSignature> xmssSignaturesSchema(final long limit) {
    return SszProgressiveListSchema.create(SszXmssSignatureSchema.INSTANCE, limit);
  }

  /** A signature field of any kind, typed as the field of a container that may hold either. */
  @SuppressWarnings("unchecked")
  public static SszSchema<SszData> asAnySignatureFieldSchema(final SszSchema<?> signatureSchema) {
    return (SszSchema<SszData>) signatureSchema;
  }

  /**
   * @throws UnsupportedOperationException if the field does not hold one BLS signature
   */
  public static BLSSignature blsSignature(final SszData signature) {
    if (signature instanceof SszSignature blsSignature) {
      return blsSignature.getSignature();
    }
    throw new UnsupportedOperationException("Signed with leanXMSS: there is no BLS signature");
  }

  /**
   * @throws UnsupportedOperationException if the field is not a list of leanXMSS signatures
   */
  public static List<XmssSignature> xmssSignatures(final SszData signatures) {
    return xmssSignatureList(signatures).stream()
        .map(signature -> ((SszXmssSignature) signature).getSignature())
        .toList();
  }

  /**
   * @throws UnsupportedOperationException if the field is not a list of leanXMSS signatures
   */
  public static int xmssSignatureCount(final SszData signatures) {
    return xmssSignatureList(signatures).size();
  }

  private static SszList<?> xmssSignatureList(final SszData signatures) {
    if (signatures instanceof SszList<?> list
        && list.getSchema().getElementSchema() instanceof SszXmssSignatureSchema) {
      return list;
    }
    throw new UnsupportedOperationException("Signed with BLS: there are no leanXMSS signatures");
  }

  public static SszList<SszXmssSignature> toSszXmssSignatures(
      final SszProgressiveListSchema<SszXmssSignature> schema,
      final List<XmssSignature> signatures) {
    return schema.createFromElements(signatures.stream().map(SszXmssSignature::new).toList());
  }

  public static boolean isXmss(final SszByteVector signature) {
    return signature instanceof SszXmssSignature;
  }

  /**
   * @throws UnsupportedOperationException if the field holds a BLS signature
   */
  public static XmssSignature xmssSignature(final SszByteVector signature) {
    if (signature instanceof SszXmssSignature xmssSignature) {
      return xmssSignature.getSignature();
    }
    throw new UnsupportedOperationException("Signed with BLS: there is no leanXMSS signature");
  }
}
