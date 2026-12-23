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

package tech.pegasys.teku.spec.genesis;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.interop.MockStartDepositGenerator;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.operations.Deposit;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.util.DepositGenerator;
import tech.pegasys.teku.spec.datastructures.util.Eip8015RemovedFields;

class GenesisGeneratorHezeTest {
  @Test
  void shouldInitializeHezeWithoutRemovedFields() {
    final Spec spec = TestSpecFactory.createMinimalHeze();
    final List<Deposit> deposits =
        new MockStartDepositGenerator(spec, new DepositGenerator(spec, true))
            .createDeposits(new MockStartValidatorKeyPairFactory().generateKeyPairs(0, 16)).stream()
                .map(Deposit::new)
                .toList();
    final Bytes32 blockHash = Bytes32.repeat((byte) 0x42);
    try (final LogCaptor logs = LogCaptor.forClass(Eip8015RemovedFields.class)) {
      final BeaconStateHeze state =
          BeaconStateHeze.required(
              spec.initializeBeaconStateFromEth1(
                  blockHash, UInt64.ZERO, deposits, Optional.empty()));
      assertThat(state.getValidators()).hasSize(16);
      assertThat(state.getValidatorPqRegistrations()).isEmpty();
      assertThat(state.getBuilderPqRegistrations()).isEmpty();
      assertThat(state.getRandaoMixes())
          .allSatisfy(mix -> assertThat(mix.get()).isEqualTo(blockHash));
      assertThat(state.getLatestBlockHeader().getBodyRoot())
          .isEqualTo(
              spec.getGenesisSchemaDefinitions()
                  .getBeaconBlockBodySchema()
                  .createGenesisBody(state)
                  .hashTreeRoot());
      assertThat(logs.getErrorLogs()).isEmpty();
    }
  }
}
