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

package tech.pegasys.teku.spec.datastructures.interop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.keystore.pq.Erc8517Mnemonic;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadBid;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.util.DepositGenerator;
import tech.pegasys.teku.spec.signatures.xmss.PqDerivedKeys;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRange;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;

/** An interop or mock genesis on PQ registers the keys the validator client derives. */
class GenesisStateBuilderPqInteropTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();

  @Test
  void registersTheXmssKeyAndVrfRootDerivedFromEachBlsKey() {
    final UInt64 genesisTime = UInt64.valueOf(1_700_000_000);
    // one validator for each slot of the minimal preset's epoch, so that every PTC has members
    final int validatorCount = spec.getGenesisSpecConfig().getSlotsPerEpoch();
    final BeaconState genesis =
        new GenesisStateBuilder()
            .spec(spec)
            .genesisTime(genesisTime)
            .addMockValidators(validatorCount)
            .build();

    final List<BLSKeyPair> keyPairs =
        new MockStartValidatorKeyPairFactory().generateKeyPairs(0, validatorCount);
    assertThat(genesis.getGenesisTime()).isEqualTo(genesisTime);
    assertThat(genesis.getValidators()).hasSize(validatorCount);
    for (int index = 0; index < validatorCount; index++) {
      final PqValidatorSeeds seeds =
          PqValidatorSeeds.deriveFromBlsSecretKey(keyPairs.get(index).getSecretKey().toBytes());
      final ValidatorPq validator = (ValidatorPq) genesis.getValidators().get(index);
      assertThat(validator.getXmssPublicKey())
          .isEqualTo(PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), PqKeyRanges.DEFAULT));
      assertThat(validator.getVrfRoot())
          .isEqualTo(PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PqKeyRanges.DEFAULT));
      assertThat(validator.getActivationEpoch()).isEqualTo(UInt64.ZERO);
    }
  }

  @Test
  void registersTheKeysOfEachMnemonicAccountAndTheGivenExecutionGenesis() {
    // the default ethereum-package mnemonic and chain ID
    final Erc8517Mnemonic mnemonic =
        Erc8517Mnemonic.of(
            "giant issue aisle success illegal bike spike question tent bar rely arctic volcano"
                + " long crawl hungry vocal artwork sniff fantasy very lucky have athlete",
            3151908);
    final Bytes32 executionBlockHash =
        Bytes32.fromHexString("0x22c5471876037bbaf1ab8e9a95c4f4aeb70e3b441424947431448f6f7da1cc48");
    final UInt64 gasLimit = UInt64.valueOf(60_000_000);
    final int validatorCount = spec.getGenesisSpecConfig().getSlotsPerEpoch();
    final BeaconState genesis =
        new GenesisStateBuilder()
            .spec(spec)
            .genesisTime(UInt64.valueOf(1_700_000_000))
            .addMockValidators(validatorCount)
            .pqMnemonic(mnemonic)
            .mockExecutionGenesis(executionBlockHash, gasLimit)
            .build();

    for (int index = 0; index < validatorCount; index++) {
      final PqValidatorSeeds seeds = mnemonic.validatorSeeds(index);
      final ValidatorPq validator = (ValidatorPq) genesis.getValidators().get(index);
      assertThat(validator.getXmssPublicKey())
          .isEqualTo(PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), PqKeyRanges.DEFAULT));
      assertThat(validator.getVrfRoot())
          .isEqualTo(PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PqKeyRanges.DEFAULT));
    }
    final ExecutionPayloadBid bid =
        BeaconStateGloas.required(genesis).getLatestExecutionPayloadBid();
    // the genesis bid builds on the execution genesis block, as the spec's test helper's does
    assertThat(bid.getParentBlockHash()).isEqualTo(executionBlockHash);
    assertThat(bid.getGasLimit()).isEqualTo(gasLimit);
    assertThat(BeaconStateGloas.required(genesis).getLatestBlockHash())
        .isEqualTo(executionBlockHash);
  }

  @Test
  void registersTheKeysOverTheGivenRanges() {
    final PqKeyRanges ranges =
        new PqKeyRanges(PqKeyRange.of(100, 4_195), PqKeyRange.of(5_000, 9_095));
    final int validatorCount = spec.getGenesisSpecConfig().getSlotsPerEpoch();
    final BeaconState genesis =
        new GenesisStateBuilder()
            .spec(spec)
            .genesisTime(UInt64.valueOf(1_700_000_000))
            .addMockValidators(validatorCount)
            .pqKeyRanges(ranges)
            .build();

    final List<BLSKeyPair> keyPairs =
        new MockStartValidatorKeyPairFactory().generateKeyPairs(0, validatorCount);
    for (int index = 0; index < validatorCount; index++) {
      final PqValidatorSeeds seeds =
          PqValidatorSeeds.deriveFromBlsSecretKey(keyPairs.get(index).getSecretKey().toBytes());
      final ValidatorPq validator = (ValidatorPq) genesis.getValidators().get(index);
      assertThat(validator.getXmssPublicKey())
          .isEqualTo(PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), ranges));
      assertThat(validator.getVrfRoot()).isEqualTo(PqDerivedKeys.vrfRoot(seeds.vrfSeed(), ranges));
    }
  }

  @Test
  void refusesAValidatorGivenByItsDepositOnly() {
    final BLSKeyPair keyPair = new MockStartValidatorKeyPairFactory().generateKeyPairs(0, 1).get(0);
    final GenesisStateBuilder builder =
        new GenesisStateBuilder()
            .spec(spec)
            .addValidator(
                new DepositGenerator(spec, true)
                    .createDepositData(
                        keyPair,
                        spec.getGenesisSpecConfig().getMaxEffectiveBalance(),
                        keyPair.getPublicKey()));

    assertThatThrownBy(builder::build)
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("given by its deposit only");
  }
}
