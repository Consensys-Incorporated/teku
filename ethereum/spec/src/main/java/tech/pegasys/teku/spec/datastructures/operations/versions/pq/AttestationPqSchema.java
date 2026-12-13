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

package tech.pegasys.teku.spec.datastructures.operations.versions.pq;

import static tech.pegasys.teku.spec.schemas.registry.SchemaTypes.AGGREGATION_BITS_SCHEMA;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitlist;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.ssz.containers.ContainerSchema4;
import tech.pegasys.teku.infrastructure.ssz.schema.ProgressiveSchemaUtils;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszBitlistSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszBitvectorSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttestationSchema;
import tech.pegasys.teku.spec.datastructures.type.SszSignatures;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignature;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;
import tech.pegasys.teku.xmss.XmssSignature;

/** A progressive container of width 4, as Gloas's, with {@code XMSSSignatures} third. */
public class AttestationPqSchema
    extends ContainerSchema4<
        AttestationPq, SszBitlist, AttestationData, SszList<SszXmssSignature>, SszBitvector>
    implements AttestationSchema<AttestationPq> {

  private static final boolean[] ACTIVE_FIELDS = ProgressiveSchemaUtils.allActive(4);

  public AttestationPqSchema(final SchemaRegistry registry, final SpecConfig specConfig) {
    super(
        "AttestationPq",
        ACTIVE_FIELDS,
        namedSchema("aggregation_bits", registry.get(AGGREGATION_BITS_SCHEMA)),
        namedSchema("data", AttestationData.SSZ_SCHEMA),
        namedSchema("signature", xmssSignaturesSchema(specConfig)),
        namedSchema(
            "committee_bits", SszBitvectorSchema.create(specConfig.getMaxCommitteesPerSlot())));
  }

  /**
   * The spec's {@code XMSSSignatures}, of at most {@code MAX_VALIDATORS_PER_COMMITTEE *
   * MAX_COMMITTEES_PER_SLOT} signatures.
   */
  public static SszProgressiveListSchema<SszXmssSignature> xmssSignaturesSchema(
      final SpecConfig specConfig) {
    return SszSignatures.xmssSignaturesSchema(
        (long) specConfig.getMaxValidatorsPerCommittee() * specConfig.getMaxCommitteesPerSlot());
  }

  @SuppressWarnings("unchecked")
  SszProgressiveListSchema<SszXmssSignature> getXmssSignaturesSchema() {
    return (SszProgressiveListSchema<SszXmssSignature>) getFieldSchema2();
  }

  @Override
  public AttestationPq createFromBackingNode(final TreeNode node) {
    return new AttestationPq(this, node);
  }

  /** PQ attestations carry leanXMSS signatures. */
  @Override
  public Attestation create(
      final SszBitlist aggregationBits,
      final AttestationData data,
      final BLSSignature signature,
      final Supplier<SszBitvector> committeeBits) {
    throw new UnsupportedOperationException("A PQ attestation carries leanXMSS signatures");
  }

  public AttestationPq create(
      final SszBitlist aggregationBits,
      final AttestationData data,
      final List<XmssSignature> signatures,
      final SszBitvector committeeBits) {
    return new AttestationPq(this, aggregationBits, data, signatures, committeeBits);
  }

  @Override
  public SszBitlist createEmptyAggregationBits() {
    return getAggregationBitsSchema().empty();
  }

  @Override
  public SszBitlistSchema<?> getAggregationBitsSchema() {
    return (SszBitlistSchema<?>) getFieldSchema0();
  }

  @Override
  public Optional<SszBitvectorSchema<?>> getCommitteeBitsSchema() {
    return Optional.of((SszBitvectorSchema<?>) getFieldSchema3());
  }

  @Override
  public boolean requiresCommitteeBits() {
    return true;
  }
}
