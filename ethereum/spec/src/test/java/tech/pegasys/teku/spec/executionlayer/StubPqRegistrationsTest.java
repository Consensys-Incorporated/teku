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

package tech.pegasys.teku.spec.executionlayer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.interop.GenesisStateBuilder;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.MutableBeaconStateHeze;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.signatures.xmss.PqDerivedKeys;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRange;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;

class StubPqRegistrationsTest {
  private static final int VALIDATOR_COUNT = 16;
  private static final PqKeyRanges RANGES =
      new PqKeyRanges(PqKeyRange.of(0, 1023), PqKeyRange.of(0, 4095));

  // Heze from genesis, Izar at epoch 1
  private final Spec spec = TestSpecFactory.createMinimalWithIzarForkEpoch(UInt64.ONE);
  private final BeaconState genesis =
      new GenesisStateBuilder().spec(spec).addMockValidators(VALIDATOR_COUNT).build();
  private final List<BLSKeyPair> keyPairs =
      new MockStartValidatorKeyPairFactory().generateKeyPairs(0, VALIDATOR_COUNT);
  private final StubPqRegistrations registrations = new StubPqRegistrations(spec, RANGES);

  @Test
  void registersTheKeysTheValidatorClientDerivesFromTheWithdrawalAddress() {
    final List<ValidatorPqRegistrationRequest> requests = registrations.getRequests(genesis);

    assertThat(requests).hasSize(VALIDATOR_COUNT);
    for (int index = 0; index < VALIDATOR_COUNT; index++) {
      final ValidatorPqRegistrationRequest request = requests.get(index);
      final PqValidatorSeeds seeds =
          PqValidatorSeeds.deriveFromBlsSecretKey(keyPairs.get(index).getSecretKey().toBytes());
      assertThat(request.getValidatorPubkey()).isEqualTo(keyPairs.get(index).getPublicKey());
      assertThat(request.getSourceAddress()).isEqualTo(GenesisStateBuilder.MOCK_WITHDRAWAL_ADDRESS);
      assertThat(request.getPqData())
          .isEqualTo(
              Bytes.concatenate(
                  PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), RANGES).toBytes(),
                  PqDerivedKeys.vrfRoot(seeds.vrfSeed(), RANGES)));
      assertThat(request.getSweepThreshold()).isZero();
    }
  }

  @Test
  void skipsAValidatorRegisteredForItself() {
    final BeaconState state =
        genesis.updated(
            mutable ->
                MutableBeaconStateHeze.required(mutable)
                    .getValidatorPqRegistrations()
                    .append(
                        SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions())
                            .getValidatorPqRegistrationSchema()
                            .create(
                                UInt64.ONE, Bytes.wrap(new byte[80]), UInt64.ONE, 0, UInt64.ZERO)));

    final List<ValidatorPqRegistrationRequest> requests = registrations.getRequests(state);
    assertThat(requests).hasSize(VALIDATOR_COUNT - 1);
    assertThat(requests)
        .extracting(ValidatorPqRegistrationRequest::getValidatorPubkey)
        .doesNotContain(keyPairs.get(1).getPublicKey());
  }
}
