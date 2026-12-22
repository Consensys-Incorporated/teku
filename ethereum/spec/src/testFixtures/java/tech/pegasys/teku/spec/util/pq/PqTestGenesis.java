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

package tech.pegasys.teku.spec.util.pq;

import static tech.pegasys.teku.spec.config.SpecConfig.GENESIS_EPOCH;
import static tech.pegasys.teku.spec.constants.WithdrawalPrefixes.BLS_WITHDRAWAL_PREFIX;
import static tech.pegasys.teku.spec.constants.WithdrawalPrefixes.COMPOUNDING_WITHDRAWAL_PREFIX;

import java.util.Collections;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.crypto.Hash;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.config.SpecConfig;
import tech.pegasys.teku.spec.config.SpecConfigElectra;
import tech.pegasys.teku.spec.datastructures.state.Fork;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.genesis.GenesisStateBuilderPq;

/**
 * The genesis state of the spec's PQ tests: create_genesis_state (helpers/genesis.py of
 * consensus-specs {@code pq-orbit}) with the spec's test keys ({@link PqTestKeys}) and placeholder
 * VRF trees ({@link PqTestVrfTrees}).
 */
public final class PqTestGenesis {
  /** The spec's GENESIS_ETH1_BLOCK_HASH, every RANDAO mix at genesis. */
  public static final Bytes32 RANDAO_MIX = Bytes32.repeat((byte) 0xda);

  /**
   * The block hash of the helper's sample genesis execution payload, which the spec computes with
   * the execution layer's block hashing.
   */
  public static final Bytes32 EXECUTION_BLOCK_HASH =
      Bytes32.fromHexString("0x74e5323ecda27ff1e0f17f8656b9775b5cc3eef19b69bda9f6dde0e3233654bc");

  public static final UInt64 GAS_LIMIT = UInt64.valueOf(30_000_000);
  public static final int DEFAULT_BUILDER_COUNT = 8;

  // The helper's withdrawal keys count down from the last of its 32 * 256 + 1 BLS test keys
  private static final int BLS_TEST_KEY_COUNT = 32 * 256 + 1;

  private PqTestGenesis() {}

  /** A genesis of {@code validatorCount} validators of MIN_ACTIVATION_BALANCE each. */
  public static BeaconState createGenesisState(final Spec spec, final int validatorCount) {
    return createGenesisState(
        spec,
        Collections.nCopies(
            validatorCount,
            SpecConfigElectra.required(spec.getGenesisSpecConfig()).getMinActivationBalance()),
        DEFAULT_BUILDER_COUNT);
  }

  public static BeaconState createGenesisState(
      final Spec spec, final List<UInt64> balances, final int builderCount) {
    return createGenesisState(spec, balances, builderCount, UInt64.ZERO);
  }

  public static BeaconState createGenesisState(
      final Spec spec,
      final List<UInt64> balances,
      final int builderCount,
      final UInt64 genesisTime) {
    final SpecConfig config = spec.getGenesisSpecConfig();
    final UInt64 minActivationBalance =
        SpecConfigElectra.required(config).getMinActivationBalance();
    final GenesisStateBuilderPq builder =
        new GenesisStateBuilderPq(spec)
            .fork(new Fork(config.getHezeForkVersion(), config.getIzarForkVersion(), GENESIS_EPOCH))
            .genesisTime(genesisTime)
            .executionBlockHash(EXECUTION_BLOCK_HASH)
            .gasLimit(GAS_LIMIT)
            .randaoMix(RANDAO_MIX);
    for (int index = 0; index < balances.size(); index++) {
      final UInt64 balance = balances.get(index);
      builder.addValidator(
          PqTestKeys.getPublicKey(index),
          PqTestVrfTrees.getRoot(index),
          getWithdrawalCredentials(index, balance.isGreaterThan(minActivationBalance)),
          balance);
    }
    final UInt64 builderBalance = config.getMinDepositAmount().times(2);
    for (int index = 0; index < builderCount; index++) {
      builder.addBuilder(
          PqTestKeys.getBuilderPublicKey(index), getBuilderExecutionAddress(index), builderBalance);
    }
    return builder.build();
  }

  /**
   * The helper's withdrawal credentials of validator {@code index}: from the BLS test key {@code
   * 8191 - index}, compounding when the balance is above MIN_ACTIVATION_BALANCE.
   */
  public static Bytes32 getWithdrawalCredentials(final int index, final boolean compounding) {
    final int withdrawalKeyIndex = Math.floorMod(32 * 256 - 1 - index, BLS_TEST_KEY_COUNT);
    final Bytes32 keyHash =
        Hash.sha256(PqTestKeys.getBlsPublicKey(withdrawalKeyIndex).toBytesCompressed());
    return compounding
        ? Bytes32.wrap(
            Bytes.concatenate(
                COMPOUNDING_WITHDRAWAL_PREFIX, Bytes.wrap(new byte[11]), keyHash.slice(12)))
        : Bytes32.wrap(Bytes.concatenate(BLS_WITHDRAWAL_PREFIX, keyHash.slice(1)));
  }

  /** The helper's execution address of builder {@code index}, from its BLS test key. */
  public static Eth1Address getBuilderExecutionAddress(final int index) {
    return Eth1Address.fromBytes(
        Hash.sha256(PqTestKeys.getBuilderBlsPublicKey(index).toBytesCompressed()).slice(12));
  }
}
