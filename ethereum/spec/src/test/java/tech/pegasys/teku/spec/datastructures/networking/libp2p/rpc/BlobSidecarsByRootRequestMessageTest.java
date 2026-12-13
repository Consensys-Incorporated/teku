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

package tech.pegasys.teku.spec.datastructures.networking.libp2p.rpc;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.ssz.SszDataAssert.assertThatSszData;

import java.util.EnumSet;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigDeneb;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsDeneb;

class BlobSidecarsByRootRequestMessageTest {

  final Spec spec = TestSpecFactory.createMinimalDeneb();
  final BlobSidecarsByRootRequestMessageSchema schema =
      SchemaDefinitionsDeneb.required(spec.forMilestone(SpecMilestone.DENEB).getSchemaDefinitions())
          .getBlobSidecarsByRootRequestMessageSchema();

  @Test
  public void shouldRoundTripViaSsz() {
    final BlobSidecarsByRootRequestMessage request =
        new BlobSidecarsByRootRequestMessage(
            schema,
            List.of(
                new BlobIdentifier(
                    Bytes32.fromHexString(
                        "0x1111111111111111111111111111111111111111111111111111111111111111"),
                    UInt64.ZERO),
                new BlobIdentifier(
                    Bytes32.fromHexString(
                        "0x2222222222222222222222222222222222222222222222222222222222222222"),
                    UInt64.ONE)));
    final Bytes data = request.sszSerialize();
    final BlobSidecarsByRootRequestMessage result = schema.sszDeserialize(data);
    assertThatSszData(result).isEqualByAllMeansTo(request);
  }

  @Test
  public void verifyMaxLengthOfContainerIsMaxRequestBlobSidecarsOfTheMilestone() {
    // TODO: back to getAllMilestonesFrom() once PQ runs its own logic
    final List<SpecMilestone> shardingMilestones =
        List.copyOf(EnumSet.range(SpecMilestone.DENEB, SpecMilestone.HEZE));

    shardingMilestones.forEach(
        milestone -> {
          final Spec spec = TestSpecFactory.createMainnet(milestone);
          final SpecConfigDeneb specConfigDeneb =
              SpecConfigDeneb.required(spec.forMilestone(milestone).getConfig());
          final BlobSidecarsByRootRequestMessageSchema milestoneSchema =
              SchemaDefinitionsDeneb.required(spec.forMilestone(milestone).getSchemaDefinitions())
                  .getBlobSidecarsByRootRequestMessageSchema();
          assertThat(milestoneSchema.getMaxLength())
              .isEqualTo(specConfigDeneb.getMaxRequestBlobSidecars());
        });
  }

  @Test
  public void shouldRejectLengthOverMaxRequestBlobSidecars() {
    final long maxLength = schema.getMaxLength();
    final long identifierSize = BlobIdentifier.SSZ_SCHEMA.getSszFixedPartSize();

    assertThat(schema.getNetworkSszLengthBounds().isWithinBounds(maxLength * identifierSize))
        .isTrue();
    assertThat(schema.getNetworkSszLengthBounds().isWithinBounds((maxLength + 1) * identifierSize))
        .isFalse();
  }
}
