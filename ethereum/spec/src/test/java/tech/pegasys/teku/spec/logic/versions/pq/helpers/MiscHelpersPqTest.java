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
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import org.apache.tuweni.units.bigints.UInt256;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszUInt64;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStatePq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq.BeaconStateSchemaPq;
import tech.pegasys.teku.spec.datastructures.state.versions.electra.PendingDeposit;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.type.SszPublicKey;
import tech.pegasys.teku.spec.datastructures.type.SszSignature;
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
          "0xe8125d20b71487d5e1436268a356a0da1f328aa21dc34480f87d5a6eaaf90c9f863e96298e3ac03c");
  private static final Bytes LEGACY_VRF_ROOT =
      Bytes.fromHexString(
          "0x9e3d21507b95e6e569bf19feed25aade886ad4a7147244b74ade0449d230a4ef00a51cd767f87331");
  private static final Bytes XMSS_KEY = Bytes.repeat((byte) 0x05, 40);
  private static final Bytes VRF_ROOT = Bytes.repeat((byte) 0x06, 40);
  private static final Bytes32 CREDENTIALS =
      Bytes32.wrap(
          Bytes.concatenate(
              Bytes.of(0x02), Bytes.wrap(new byte[11]), Bytes.repeat((byte) 0x11, 20)));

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
  void legacyKeysMatchTheSpec() {
    assertThat(MiscHelpersPq.computeLegacyXmssPubkey(BLS_PUBKEY)).isEqualTo(LEGACY_XMSS_PUBKEY);
    assertThat(MiscHelpersPq.computeLegacyVrfRoot(BLS_PUBKEY)).isEqualTo(LEGACY_VRF_ROOT);
  }

  @Test
  void depositPubkeyIsTheSuffixOfAPrefixedKey() {
    assertThat(MiscHelpersPq.computeDepositPubkey(prefixed(XMSS_KEY)))
        .isEqualTo(XmssPublicKey.fromBytes(XMSS_KEY));
    assertThat(MiscHelpersPq.computeDepositPubkey(BLS_PUBKEY)).isEqualTo(LEGACY_XMSS_PUBKEY);
  }

  // compute_validator_deposit_pubkey binds a legacy key to the withdrawal credentials
  @Test
  void validatorDepositPubkeyBindsALegacyKeyToItsCredentials() {
    assertThat(MiscHelpersPq.computeValidatorDepositPubkey(prefixed(XMSS_KEY), CREDENTIALS))
        .isEqualTo(XmssPublicKey.fromBytes(XMSS_KEY));
    assertThat(MiscHelpersPq.computeValidatorDepositPubkey(BLS_PUBKEY, Bytes32.ZERO))
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0xb0656835260d825fc70c4727b5e155f22c6396d6cdf91bccf283f8a70f068625dda3c82baf8ea4cb"));
    assertThat(MiscHelpersPq.computeValidatorDepositPubkey(BLS_PUBKEY, CREDENTIALS))
        .isEqualTo(
            XmssPublicKey.fromHexString(
                "0x30aced2783be4703230edff465bfe8c871e236777a17ebbda3012eb97970a6fd47fa4f0e2628bf03"));
  }

  @Test
  void depositVrfRootIsTheSignaturePrefixOfAnXmssDeposit() {
    final Bytes signature = Bytes.concatenate(VRF_ROOT, Bytes.repeat((byte) 0x09, 56));
    assertThat(MiscHelpersPq.computeDepositVrfRoot(deposit(prefixed(XMSS_KEY), signature)))
        .isEqualTo(VRF_ROOT);
    assertThat(MiscHelpersPq.computeDepositVrfRoot(deposit(BLS_PUBKEY, signature)))
        .isEqualTo(LEGACY_VRF_ROOT);
  }

  @Test
  void pendingValidatorMatchesByDepositPubkey() {
    final List<PendingDeposit> deposits =
        List.of(
            deposit(BLS_PUBKEY, Bytes.wrap(new byte[96])),
            deposit(prefixed(XMSS_KEY), Bytes.wrap(new byte[96])));
    assertThat(miscHelpers.isPendingValidator(deposits, XmssPublicKey.fromBytes(XMSS_KEY)))
        .isTrue();
    // A legacy deposit's key is bound to its credentials, all zero here
    assertThat(
            miscHelpers.isPendingValidator(
                deposits, MiscHelpersPq.computeValidatorDepositPubkey(BLS_PUBKEY, Bytes32.ZERO)))
        .isTrue();
    assertThat(miscHelpers.isPendingValidator(deposits, LEGACY_XMSS_PUBKEY)).isFalse();
    assertThat(
            miscHelpers.isPendingValidator(
                deposits, XmssPublicKey.fromBytes(Bytes.repeat((byte) 0x07, 40))))
        .isFalse();
  }

  // compute_balance_weighted_selection against the executable spec: PQ keeps Gloas's, which draws
  // by balances up to MAX_EFFECTIVE_BALANCE_ELECTRA
  @Test
  void balanceWeightedSelectionMatchesTheSpec() {
    final BeaconStatePq state = stateWithBalances(32, 2048, 1024, 2048, 1, 100, 1500, 64);
    final Bytes32 seed = Hash.sha256(Bytes.wrap("seed".getBytes(StandardCharsets.US_ASCII)));
    final IntList all = IntList.of(0, 1, 2, 3, 4, 5, 6, 7);
    assertThat(
            (List<Integer>)
                miscHelpers.computeBalanceWeightedSelection(state, all, seed, 12, false))
        .containsExactly(1, 3, 6, 1, 2, 3, 6, 1, 3, 1, 2, 3);
    assertThat(
            (List<Integer>) miscHelpers.computeBalanceWeightedSelection(state, all, seed, 12, true))
        .containsExactly(2, 1, 6, 3, 1, 3, 1, 6, 3, 2, 1, 6);
    assertThat(
            (List<Integer>)
                miscHelpers.computeBalanceWeightedSelection(
                    state, IntList.of(6, 1, 3), seed, 5, false))
        .containsExactly(6, 1, 3, 6, 1);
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
        XmssPublicKey.fromBytes(XMSS_KEY),
        VRF_ROOT,
        Bytes32.ZERO,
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

  private static PendingDeposit deposit(final Bytes pubkey, final Bytes signature) {
    return new PendingDeposit.PendingDepositSchema()
        .create(
            new SszPublicKey(Bytes48.wrap(pubkey)),
            SszBytes32.of(Bytes32.ZERO),
            SszUInt64.of(UInt64.valueOf(32 * ETH)),
            new SszSignature(BLSSignature.fromBytesCompressed(signature)),
            SszUInt64.of(UInt64.ZERO));
  }
}
