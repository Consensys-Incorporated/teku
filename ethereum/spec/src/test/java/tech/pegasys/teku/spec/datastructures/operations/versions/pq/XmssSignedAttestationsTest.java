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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitlist;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBitvector;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.datastructures.operations.Attestation;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashingSchema;
import tech.pegasys.teku.spec.datastructures.operations.IndexedAttestation;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestation;
import tech.pegasys.teku.spec.datastructures.operations.SingleAttestationSchema;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssSignature;

class XmssSignedAttestationsTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SchemaRegistry registry =
      spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions().getSchemaRegistry();
  private final SpecConfig config = spec.forMilestone(SpecMilestone.IZAR).getConfig();

  private final AttestationPqSchema attestationSchema = new AttestationPqSchema(registry, config);
  private final IndexedAttestationPqSchema indexedSchema =
      new IndexedAttestationPqSchema("IndexedAttestationPq", registry, config);
  private final SingleAttestationSchema singleSchema =
      new SingleAttestationSchema("SingleAttestationPq", SszXmssSignatureSchema.INSTANCE);

  private final AttestationData data = dataStructureUtil.randomAttestationData();
  private final XmssSignature signature1 = XmssSignature.stub();
  private final XmssSignature signature2 =
      XmssSignature.fromBytes(Bytes.repeat((byte) 0x22, XmssSignature.stub().toBytes().size()));

  @Test
  void attestationCarriesASignaturePerParticipant() {
    final SszBitlist bits = attestationSchema.createAggregationBitsOf(4, 1, 3);
    final SszBitvector committeeBits =
        attestationSchema.getCommitteeBitsSchema().orElseThrow().ofBits(0);
    final AttestationPq attestation =
        attestationSchema.create(bits, data, List.of(signature1, signature2), committeeBits);

    assertThat(attestationSchema.getFieldNames())
        .containsExactly("aggregation_bits", "data", "signature", "committee_bits");
    assertThat(attestation.getXmssSignatures()).containsExactly(signature1, signature2);
    assertThat(attestation.getCommitteeIndicesRequired()).containsExactly(UInt64.ZERO);
    assertThat(attestationSchema.sszDeserialize(attestation.sszSerialize())).isEqualTo(attestation);
  }

  @Test
  void attestationHasNoBlsAggregate() {
    final AttestationPq attestation =
        attestationSchema.create(
            attestationSchema.createEmptyAggregationBits(),
            data,
            List.of(),
            attestationSchema.createEmptyCommitteeBits().orElseThrow());

    assertThatThrownBy(attestation::getAggregateSignature)
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(
            () ->
                attestationSchema.create(
                    attestation.getAggregationBits(),
                    data,
                    dataStructureUtil.randomSignature(),
                    () -> attestation.getCommitteeBitsRequired()))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void blsAttestationHasNoXmssSignatures() {
    final Attestation blsAttestation =
        new DataStructureUtil(TestSpecFactory.createMinimalHeze()).randomAttestation();

    assertThatThrownBy(blsAttestation::getXmssSignatures)
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void signatureListIsLimitedByCommitteeSizeTimesCommittees() {
    assertThat(AttestationPqSchema.xmssSignaturesSchema(config).getMaxLength())
        .isEqualTo((long) config.getMaxValidatorsPerCommittee() * config.getMaxCommitteesPerSlot());
  }

  @Test
  void indexedAttestationCarriesXmssSignaturesInIndexOrder() {
    final IndexedAttestation indexed =
        indexedSchema.create(
            indexedSchema.getAttestingIndicesSchema().of(UInt64.valueOf(3), UInt64.valueOf(7)),
            data,
            List.of(signature1, signature2));

    assertThat(indexedSchema.isXmssSigned()).isTrue();
    assertThat(indexed.isXmssSigned()).isTrue();
    assertThat(indexed.getXmssSignatures()).containsExactly(signature1, signature2);
    assertThatThrownBy(indexed::getSignature).isInstanceOf(UnsupportedOperationException.class);
    assertThat(indexedSchema.sszDeserialize(indexed.sszSerialize())).isEqualTo(indexed);
  }

  @Test
  void xmssIndexedSchemaRefusesABlsSignature() {
    assertThatThrownBy(
            () ->
                indexedSchema.create(
                    indexedSchema.getAttestingIndicesSchema().of(List.of()),
                    data,
                    dataStructureUtil.randomSignature()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void blsIndexedAttestationIsUnchanged() {
    final IndexedAttestation blsIndexed =
        new DataStructureUtil(TestSpecFactory.createMinimalHeze()).randomIndexedAttestation();

    assertThat(blsIndexed.isXmssSigned()).isFalse();
    assertThat(blsIndexed.getSignature()).isNotNull();
    assertThatThrownBy(blsIndexed::getXmssSignatures)
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void attesterSlashingTakesTheXmssIndexedAttestations() {
    final AttesterSlashingSchema slashingSchema =
        new AttesterSlashingSchema("AttesterSlashingPq", indexedSchema);
    final IndexedAttestation indexed =
        indexedSchema.create(
            indexedSchema.getAttestingIndicesSchema().of(UInt64.ONE), data, List.of(signature1));
    final AttesterSlashing slashing = slashingSchema.create(indexed, indexed);

    assertThat(slashing.getAttestation1().getXmssSignatures()).containsExactly(signature1);
    assertThat(slashing.getIntersectingValidatorIndices()).containsExactly(UInt64.ONE);
    assertThat(slashingSchema.sszDeserialize(slashing.sszSerialize())).isEqualTo(slashing);
  }

  @Test
  void singleAttestationCarriesOneXmssSignature() {
    final SingleAttestation single =
        singleSchema.create(UInt64.ONE, UInt64.valueOf(5), data, signature2);

    assertThat(singleSchema.isXmssSigned()).isTrue();
    assertThat(single.isXmssSigned()).isTrue();
    assertThat(single.getXmssSignature()).isEqualTo(signature2);
    assertThat(single.getValidatorIndexRequired()).isEqualTo(UInt64.valueOf(5));
    assertThatThrownBy(single::getSignature).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(single::getAggregateSignature)
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(
            () ->
                singleSchema.create(
                    UInt64.ONE, UInt64.ONE, data, dataStructureUtil.randomSignature()))
        .isInstanceOf(IllegalStateException.class);
    assertThat(singleSchema.sszDeserialize(single.sszSerialize())).isEqualTo(single);
  }

  @Test
  void blsSingleAttestationIsUnchanged() {
    final SingleAttestationSchema blsSchema = new SingleAttestationSchema();
    final SingleAttestation single =
        blsSchema.create(UInt64.ONE, UInt64.ONE, data, dataStructureUtil.randomSignature());

    assertThat(single.isXmssSigned()).isFalse();
    assertThat(single.sszSerialize().size()).isEqualTo(8 + 8 + 128 + 96);
    assertThatThrownBy(single::getXmssSignature).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> blsSchema.create(UInt64.ONE, UInt64.ONE, data, signature1))
        .isInstanceOf(IllegalStateException.class);
  }
}
