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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.OptionalLong;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.constants.PqConstants;
import tech.pegasys.teku.spec.datastructures.operations.ProposerSlashing;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignature;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssSignature;

class XmssSignedBlockContainersTest {

  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SignedBeaconBlockSchema blsSchema =
      spec.getGenesisSchemaDefinitions().getSignedBeaconBlockSchema();
  // Built directly: the PQ milestone does not use XMSS-signed blocks yet
  private final SignedBeaconBlockSchema xmssSchema =
      new SignedBeaconBlockSchema(
          blsSchema.getBlockSchema(),
          "SignedBeaconBlockPq",
          SszXmssSignatureSchema.INSTANCE,
          OptionalLong.empty());

  @Test
  void xmssSignatureFieldHasTheSpecSize() {
    assertThat(SszXmssSignatureSchema.INSTANCE.getLength())
        .isEqualTo(PqConstants.XMSS_SIGNATURE_SIZE)
        .isEqualTo(1894);
    assertThat(SszXmssSignature.empty().getBytes().isZero()).isTrue();
    assertThat(SszXmssSignature.empty().getBytes().size()).isEqualTo(1894);
  }

  @Test
  void xmssSignedBlockRoundTrips() {
    final XmssSignature signature = randomXmssSignature();
    final SignedBeaconBlock block =
        xmssSchema.create(dataStructureUtil.randomBeaconBlock(), signature);

    final Bytes ssz = block.sszSerialize();
    final SignedBeaconBlock decoded = xmssSchema.sszDeserialize(ssz);

    assertThat(decoded).isEqualTo(block);
    assertThat(decoded.hashTreeRoot()).isEqualTo(block.hashTreeRoot());
    assertThat(decoded.isXmssSigned()).isTrue();
    assertThat(decoded.getXmssSignature()).isEqualTo(signature);
    assertThat(ssz.size())
        .isEqualTo(4 + PqConstants.XMSS_SIGNATURE_SIZE + block.getMessage().sszSerialize().size());
    assertThatThrownBy(decoded::getSignature).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void blsSignedBlockIsUnchanged() {
    final SignedBeaconBlock block = dataStructureUtil.randomSignedBeaconBlock(5);
    final Bytes ssz = block.sszSerialize();

    assertThat(block.isXmssSigned()).isFalse();
    assertThat(ssz.size()).isEqualTo(4 + 96 + block.getMessage().sszSerialize().size());
    assertThat(blsSchema.sszDeserialize(ssz).getSignature()).isEqualTo(block.getSignature());
    assertThatThrownBy(block::getXmssSignature).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void aSchemaRefusesTheOtherSignatureKind() {
    final BeaconBlock message = dataStructureUtil.randomBeaconBlock();
    assertThat(xmssSchema.isXmssSigned()).isTrue();
    assertThat(blsSchema.isXmssSigned()).isFalse();
    assertThatThrownBy(() -> xmssSchema.create(message, dataStructureUtil.randomSignature()))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> blsSchema.create(message, randomXmssSignature()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void headerKeepsTheBlocksSignatureKind() {
    final XmssSignature signature = randomXmssSignature();
    final SignedBeaconBlock block =
        xmssSchema.create(dataStructureUtil.randomBeaconBlock(), signature);

    final SignedBeaconBlockHeader header = block.asHeader();

    assertThat(header.getSchema()).isSameAs(SignedBeaconBlockHeader.SSZ_SCHEMA_PQ);
    assertThat(header.isXmssSigned()).isTrue();
    assertThat(header.getXmssSignature()).isEqualTo(signature);
    assertThat(header.getMessage().hashTreeRoot()).isEqualTo(block.getMessage().hashTreeRoot());
    assertThat(SignedBeaconBlockHeader.SSZ_SCHEMA_PQ.sszDeserialize(header.sszSerialize()))
        .isEqualTo(header);
    assertThatThrownBy(header::getSignature).isInstanceOf(UnsupportedOperationException.class);

    final SignedBeaconBlockHeader blsHeader =
        dataStructureUtil.randomSignedBeaconBlock(3).asHeader();
    assertThat(blsHeader.getSchema()).isSameAs(SignedBeaconBlockHeader.SSZ_SCHEMA);
    assertThat(blsHeader.isXmssSigned()).isFalse();
  }

  @Test
  void proposerSlashingTakesItsHeadersSchema() {
    final SignedBeaconBlockHeader header1 =
        xmssSchema.create(dataStructureUtil.randomBeaconBlock(), randomXmssSignature()).asHeader();
    final SignedBeaconBlockHeader header2 =
        xmssSchema.create(dataStructureUtil.randomBeaconBlock(), randomXmssSignature()).asHeader();

    final ProposerSlashing slashing = new ProposerSlashing(header1, header2);

    assertThat(slashing.getSchema()).isSameAs(ProposerSlashing.SSZ_SCHEMA_PQ);
    assertThat(ProposerSlashing.SSZ_SCHEMA_PQ.sszDeserialize(slashing.sszSerialize()))
        .isEqualTo(slashing);
    assertThat(slashing.getHeader2().getXmssSignature()).isEqualTo(header2.getXmssSignature());
    assertThat(dataStructureUtil.randomProposerSlashing().getSchema())
        .isSameAs(ProposerSlashing.SSZ_SCHEMA);
  }

  @Test
  void schemaDefinitionsGiveTheProposerSlashingSchemaOfTheirFork() {
    assertThat(
            TestSpecFactory.createMinimalPq()
                .getGenesisSchemaDefinitions()
                .getProposerSlashingSchema())
        .isSameAs(ProposerSlashing.SSZ_SCHEMA_PQ);
    assertThat(spec.getGenesisSchemaDefinitions().getProposerSlashingSchema())
        .isSameAs(ProposerSlashing.SSZ_SCHEMA);
  }

  @Test
  void slotIsReadFromAnXmssSignedBlocksBytes() {
    final BeaconBlock message = dataStructureUtil.randomBeaconBlock(UInt64.valueOf(1234));
    final SignedBeaconBlock block = xmssSchema.create(message, randomXmssSignature());

    assertThat(BeaconBlockInvariants.extractSignedBlockContainerSlot(block.sszSerialize()))
        .isEqualTo(UInt64.valueOf(1234));
  }

  private XmssSignature randomXmssSignature() {
    return XmssSignature.fromBytes(dataStructureUtil.randomBytes(PqConstants.XMSS_SIGNATURE_SIZE));
  }
}
