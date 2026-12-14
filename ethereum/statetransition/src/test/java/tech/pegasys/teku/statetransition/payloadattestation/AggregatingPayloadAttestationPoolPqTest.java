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

package tech.pegasys.teku.statetransition.payloadattestation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.SafeFutureAssert;
import tech.pegasys.teku.infrastructure.metrics.StubMetricsSystem;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.PayloadAttestationMessage;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.util.PoolFactory;
import tech.pegasys.teku.statetransition.validation.InternalValidationResult;

class AggregatingPayloadAttestationPoolPqTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final PayloadAttestationMessageGossipValidator validator =
      mock(PayloadAttestationMessageGossipValidator.class);
  private final StubMetricsSystem metricsSystem = new StubMetricsSystem();
  private final AggregatingPayloadAttestationPool pool =
      new AggregatingPayloadAttestationPool(
          spec,
          validator,
          new PoolFactory(metricsSystem).createPendingPoolForPayloadAttestations(spec, 100),
          metricsSystem);

  @Test
  void keepsPtcMessagesForForkChoiceButGivesNoAggregates() {
    when(validator.validate(any()))
        .thenReturn(SafeFuture.completedFuture(InternalValidationResult.ACCEPT));
    final List<PayloadAttestationMessage> validated = new ArrayList<>();
    pool.subscribeValidatedOperationAdded(
        (message, validationStatus, fromNetwork) -> validated.add(message.getMessage()));
    final PayloadAttestationMessage message = dataStructureUtil.randomPayloadAttestationMessage();

    SafeFutureAssert.safeJoin(pool.addLocal(message));

    assertThat(validated).containsExactly(message);
    // An XMSS-signed PTC message does not aggregate, and PQ blocks carry no payload attestations
    assertThat(pool.getPayloadAttestations(dataStructureUtil.randomBeaconState())).isEmpty();
  }
}
