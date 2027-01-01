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

package tech.pegasys.teku.beaconrestapi.v2.beacon;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_BAD_REQUEST;

import java.util.Collections;
import java.util.Locale;
import java.util.Optional;
import okhttp3.Response;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import tech.pegasys.teku.beaconrestapi.AbstractDataBackedRestAPIIntegrationTest;
import tech.pegasys.teku.beaconrestapi.handlers.v1.beacon.PostAttesterSlashing;
import tech.pegasys.teku.beaconrestapi.handlers.v2.beacon.PostAttesterSlashingV2;
import tech.pegasys.teku.infrastructure.json.JsonTestUtil;
import tech.pegasys.teku.infrastructure.json.JsonUtil;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttesterSlashing;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.statetransition.validation.AttesterSlashingRejection;

public class PostAttesterSlashingRejectionIntegrationTest
    extends AbstractDataBackedRestAPIIntegrationTest {

  @ParameterizedTest
  @EnumSource(
      value = SpecMilestone.class,
      names = {"GLOAS", "HEZE"})
  void shouldRejectBeforePoolWhenAttesterSlashingsAreDisabled(final SpecMilestone milestone)
      throws Exception {
    attesterSlashingRejection = AttesterSlashingRejection.ENABLED;
    startRestAPIAtGenesis(
        TestSpecFactory.createMinimalWithAttesterSlashingsDisabledEpoch(milestone, UInt64.ZERO));
    final AttesterSlashing slashing = new DataStructureUtil(spec).randomAttesterSlashing();
    final String body = JsonUtil.serialize(slashing, slashing.getSchema().getJsonTypeDefinition());

    assertRejected(
        post(
            PostAttesterSlashingV2.ROUTE,
            body,
            Collections.emptyMap(),
            Optional.of(milestone.name().toLowerCase(Locale.ROOT))));
    assertRejected(post(PostAttesterSlashing.ROUTE, body));
    verify(attesterSlashingPool, never()).addLocal(any());
  }

  private void assertRejected(final Response response) throws Exception {
    assertThat(response.code()).isEqualTo(SC_BAD_REQUEST);
    assertThat(JsonTestUtil.parseAsJsonNode(response.body().string()).get("message").asText())
        .isEqualTo(AttesterSlashingRejection.SLASHING_REJECTED);
  }
}
