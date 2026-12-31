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

package tech.pegasys.teku.spec.logic.versions.pq.helpers;

import static org.assertj.core.api.Assertions.assertThat;

import it.unimi.dsi.fastutil.ints.IntList;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import org.apache.tuweni.units.bigints.UInt256;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

class MiscHelpersPqTest {
  private static final long ETH = 1_000_000_000L;
  // pubkeys[0] of the spec's test keys
  private static final Bytes BLS_PUBKEY =
      Bytes.fromHexString(
          "0x97f1d3a73197d7942695638c4fa9ac0fc3688c4f9774b905a14e3a3f171bac586c55e83ff97a1aeffb3af00adb22c6bb");
  private static final XmssPublicKey LEGACY_XMSS_PUBKEY =
      XmssPublicKey.fromHexString(
          "0x97f1d3a73197d7942695638c4fa9ac0fc3688c4f9774b905a14e3a3f171bac586c55e83ff97a1aef");
  private static final Bytes XMSS_KEY = Bytes.repeat((byte) 0x05, 40);
  private static final Bytes VRF_ROOT = Bytes.repeat((byte) 0x06, 40);

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final SpecConfigPq config =
      SpecConfigPq.required(spec.forMilestone(SpecMilestone.IZAR).getConfig());
  private final SchemaDefinitionsPq schemaDefinitions =
      SchemaDefinitionsPq.required(spec.forMilestone(SpecMilestone.IZAR).getSchemaDefinitions());
  private final MiscHelpersPq miscHelpers =
      new MiscHelpersPq(config, new PredicatesPq(config), schemaDefinitions);

  @Test
  void everyNodeSubscribesToTheOneAttestationSubnet() {
    assertThat(miscHelpers.getSubnetsPerNode()).isEqualTo(config.getSubnetsPerNodeIzar());
    for (final String nodeId : List.of("0x00", "0x01", "0xffff", "0x" + "ab".repeat(32))) {
      for (final long epoch : List.of(0L, 1L, 255L, 256L, 100_000L)) {
        assertThat(
                miscHelpers.computeSubscribedSubnets(
                    UInt256.fromHexString(nodeId), UInt64.valueOf(epoch)))
            .containsExactly(UInt64.ZERO);
      }
    }
  }

  @Test
  void signingRootIsPaddedTo40Bytes() {
    final Checkpoint checkpoint = new Checkpoint(UInt64.valueOf(3), Bytes32.repeat((byte) 0x42));
    final Bytes32 domain = Bytes32.repeat((byte) 0x07);
    // compute_signing_root of the executable spec
    assertThat(miscHelpers.computeSigningRoot(checkpoint, domain))
        .isEqualTo(
            Bytes.fromHexString(
                "0x0ddcb6ae098b92554e75f897ff827623858b03e77269741aef57b1f9f5d6c3350000000000000000"));
    assertThat(miscHelpers.computeSigningRoot(UInt64.ONE, domain).size()).isEqualTo(40);
  }

  @Test
  void aLegacyKeyIsTheStartOfTheBlsKey() {
    assertThat(MiscHelpersPq.computeLegacyXmssPubkey(BLS_PUBKEY)).isEqualTo(LEGACY_XMSS_PUBKEY);
  }

  @Test
  void theCoreHasOneSizeWithoutACycle() {
    for (final long epoch : List.of(0L, 1L, 15L, 100L)) {
      assertThat(miscHelpers.computeCoreSize(UInt64.valueOf(epoch))).isEqualTo(224);
    }
  }

  // compute_core_size of the executable spec with the mainnet values of the Orbit measurements:
  // 128 to 608 core votes in a slot, each size for two epochs
  @Test
  void theCoreGrowsThroughItsSizeCycle() {
    final SpecConfigPq mainnet =
        SpecConfigPq.required(TestSpecFactory.createMainnetPq().getGenesisSpecConfig());
    final MiscHelpersPq mainnetHelpers =
        new MiscHelpersPq(mainnet, new PredicatesPq(mainnet), schemaDefinitions);
    final List<Integer> sizes =
        IntStream.range(0, 32)
            .mapToObj(epoch -> mainnetHelpers.computeCoreSize(UInt64.valueOf(epoch)))
            .toList();
    assertThat(sizes)
        .containsExactly(
            4096, 4096, 5120, 5120, 6144, 6144, 7168, 7168, 8192, 8192, 9216, 9216, 10240, 10240,
            11264, 11264, 12288, 12288, 13312, 13312, 14336, 14336, 15360, 15360, 16384, 16384,
            17408, 17408, 18432, 18432, 19456, 19456);
    assertThat(mainnetHelpers.computeCoreSize(UInt64.valueOf(32))).isEqualTo(4096);
    assertThat(mainnetHelpers.computeCoreSize(UInt64.valueOf(1_000_003))).isEqualTo(5120);
  }

  // A share of the growth that does not divide evenly is rounded down to whole slots
  @Test
  void theCoreGrowsByWholeSlots() {
    final SpecConfigPq uneven =
        SpecConfigPq.required(
            TestSpecFactory.createMinimalPq(
                    builder ->
                        builder.pqBuilder(
                            pq ->
                                pq.coreSize(8)
                                    .coreSizeMax(48)
                                    .coreSizeCycleEpochs(4)
                                    .coreSizeHoldEpochs(3)))
                .getGenesisSpecConfig());
    final MiscHelpersPq helpers =
        new MiscHelpersPq(uneven, new PredicatesPq(uneven), schemaDefinitions);
    assertThat(IntStream.range(0, 13).map(epoch -> helpers.computeCoreSize(UInt64.valueOf(epoch))))
        .containsExactly(8, 8, 8, 16, 16, 16, 32, 32, 32, 48, 48, 48, 8);
  }

  @Test
  void requestPubkeyIsTheXmssKeyAfterThePrefix() {
    final XmssPublicKey xmssKey = XmssPublicKey.fromBytes(XMSS_KEY);
    final Bytes48 requestPubkey = MiscHelpersPq.computeRequestPubkey(xmssKey);
    assertThat(requestPubkey).isEqualTo(prefixed(XMSS_KEY));
    assertThat(MiscHelpersPq.computeRequestXmssPubkey(requestPubkey)).isEqualTo(xmssKey);
  }

  // compute_balance_weighted_selection against the executable spec, which draws by balances up to
  // MAX_EFFECTIVE_BALANCE_IZAR
  @Test
  void balanceWeightedSelectionMatchesTheSpec() {
    final BeaconStatePq state = stateWithBalances(32, 2048, 1024, 2048, 1, 100, 1500, 64);
    final Bytes32 seed = Hash.sha256(Bytes.wrap("seed".getBytes(StandardCharsets.US_ASCII)));
    final IntList all = IntList.of(0, 1, 2, 3, 4, 5, 6, 7);
    assertThat(
            (List<Integer>)
                miscHelpers.computeBalanceWeightedSelection(state, all, seed, 12, false))
        .containsExactly(1, 3, 3, 3, 1, 1, 6, 1, 1, 6, 3, 6);
    assertThat(
            (List<Integer>) miscHelpers.computeBalanceWeightedSelection(state, all, seed, 12, true))
        .containsExactly(3, 2, 1, 3, 2, 1, 6, 1, 1, 6, 3, 3);
    assertThat(
            (List<Integer>)
                miscHelpers.computeBalanceWeightedSelection(
                    state, IntList.of(6, 1, 3), seed, 5, false))
        .containsExactly(1, 3, 3, 6, 6);
  }

  @Test
  void toVersionPqIsSelf() {
    assertThat(MiscHelpersPq.required(miscHelpers)).isSameAs(miscHelpers);
    assertThat(spec.forMilestone(SpecMilestone.HEZE).miscHelpers().toVersionPq()).isEmpty();
  }

  private BeaconStatePq stateWithBalances(final long... balancesEth) {
    final BeaconStateSchemaPq schema =
        BeaconStateSchemaPq.create(config, schemaDefinitions.getSchemaRegistry());
    return schema
        .createEmpty()
        .updatedPq(
            state -> {
              for (final long balance : balancesEth) {
                state.getValidators().append(validator(UInt64.valueOf(balance * ETH)));
              }
            });
  }

  private static ValidatorPq validator(final UInt64 effectiveBalance) {
    return new ValidatorPq(
        0,
        XmssPublicKey.fromBytes(XMSS_KEY),
        VRF_ROOT,
        Eth1Address.ZERO,
        UInt64.valueOf(32_000_000_000L),
        effectiveBalance,
        false,
        UInt64.ZERO,
        UInt64.ZERO,
        UInt64.MAX_VALUE,
        UInt64.MAX_VALUE);
  }

  private static Bytes prefixed(final Bytes key) {
    return Bytes.concatenate(Bytes.wrap(new byte[8]), key);
  }
}
