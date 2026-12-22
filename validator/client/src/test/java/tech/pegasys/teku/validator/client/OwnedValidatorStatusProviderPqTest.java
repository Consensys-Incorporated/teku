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

package tech.pegasys.teku.validator.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;
import static tech.pegasys.teku.spec.generator.signatures.NoOpLocalSigner.NO_OP_SIGNER;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.api.response.ValidatorStatus;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.json.types.beacon.StateValidatorData;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;
import tech.pegasys.teku.xmss.XmssPublicKey;

class OwnedValidatorStatusProviderPqTest {

  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ValidatorApiChannel validatorApiChannel = mock(ValidatorApiChannel.class);
  private final OwnedValidators ownedValidators = new OwnedValidators();

  @Test
  void looksUpPqValidatorsByTheirXmssKeys() {
    final BLSPublicKey blsKey = dataStructureUtil.randomPublicKey();
    final XmssPublicKey xmssKey = dataStructureUtil.randomXmssPublicKey();
    final XmssSigner xmssSigner = mock(XmssSigner.class);
    when(xmssSigner.getPublicKey()).thenReturn(xmssKey);
    ownedValidators.addValidator(
        new Validator(
            blsKey,
            NO_OP_SIGNER,
            Optional::empty,
            true,
            Optional.of(new PqValidatorKeys(xmssSigner, null))));
    final StateValidatorData data =
        new StateValidatorData(
            UInt64.valueOf(7),
            UInt64.THIRTY_TWO_ETH,
            ValidatorStatus.active_ongoing,
            new ValidatorPq(
                0,
                xmssKey,
                dataStructureUtil.randomVrfRoot(),
                dataStructureUtil.randomEth1Address(),
                UInt64.valueOf(32_000_000_000L),
                UInt64.THIRTY_TWO_ETH,
                false,
                UInt64.ZERO,
                UInt64.ZERO,
                UInt64.MAX_VALUE,
                UInt64.MAX_VALUE));
    // A PQ registry has no BLS keys
    when(validatorApiChannel.getValidatorStatuses(Set.of(blsKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of())));
    when(validatorApiChannel.getValidatorStatusesByXmssKey(Set.of(xmssKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(xmssKey, data))));
    final OwnedValidatorStatusProvider provider =
        new OwnedValidatorStatusProvider(
            new StubMetricsSystem(),
            ownedValidators,
            validatorApiChannel,
            spec,
            new StubAsyncRunner());
    final AtomicReference<Map<BLSPublicKey, ValidatorStatus>> statuses = new AtomicReference<>();
    provider.subscribeValidatorStatusesUpdates(
        (validatorStatuses, possibleMissingEvents) -> statuses.set(validatorStatuses));

    provider.onSlot(UInt64.ONE);

    assertThatSafeFuture(provider.start()).isCompleted();

    assertThat(statuses.get()).containsExactly(Map.entry(blsKey, ValidatorStatus.active_ongoing));
  }
}
