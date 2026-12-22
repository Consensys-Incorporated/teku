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

package tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.versions.pq;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.ssz.SszDataAssert.assertThatSszData;

import it.unimi.dsi.fastutil.ints.IntList;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc.metadata.versions.fulu.MetadataMessageSchemaFulu;

class MetadataMessagePqTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final MetadataMessageSchemaPq schema =
      (MetadataMessageSchemaPq)
          spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions().getMetadataMessageSchema();

  // seq_number, attnets with bit 0 set (ATTESTATION_SUBNET_COUNT bits), custody_group_count
  private final Bytes expectedSsz =
      Bytes.fromHexString("0x2300000000000000" + "0100000000000000" + "0400000000000000");

  private final MetadataMessagePq message =
      schema.create(
          UInt64.valueOf(0x23), IntList.of(0), IntList.of(1, 2), Optional.of(UInt64.valueOf(4)));

  @Test
  void shouldHaveNoSyncnets() {
    assertThat(schema.getFieldNames())
        .containsExactly("seq_number", "attnets", "custody_group_count");
    assertThat(message.getOptionalSyncnets()).isEmpty();
    assertThat(message.getOptionalCustodyGroupCount()).contains(UInt64.valueOf(4));
    assertThat(message.getAttnets().size())
        .isEqualTo(spec.getNetworkingConfig().getAttestationSubnetCount());
  }

  @Test
  void shouldSerializeToSsz() {
    assertThat(message.sszSerialize()).isEqualTo(expectedSsz);
  }

  @Test
  void shouldDeserializeFromSsz() {
    assertThatSszData(schema.sszDeserialize(expectedSsz)).isEqualByAllMeansTo(message);
  }

  @Test
  void gloasKeepsTheFuluMetadata() {
    assertThat(
            spec.forMilestone(SpecMilestone.GLOAS)
                .getSchemaDefinitions()
                .getMetadataMessageSchema())
        .isInstanceOf(MetadataMessageSchemaFulu.class);
  }
}
