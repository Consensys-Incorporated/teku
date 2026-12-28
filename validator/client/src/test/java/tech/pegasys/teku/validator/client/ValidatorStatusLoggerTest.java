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
import static tech.pegasys.teku.spec.generator.signatures.NoOpLocalSigner.NO_OP_SIGNER;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.infrastructure.logging.LogCaptor;
import tech.pegasys.teku.api.response.ValidatorStatus;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;

class ValidatorStatusLoggerTest {
  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createDefault());
  private final OwnedValidators validators = new OwnedValidators();
  private final Map<BLSPublicKey, ValidatorStatus> statuses = new HashMap<>();
  private final ValidatorStatusLogger logger = new ValidatorStatusLogger(validators);
  private final LogCaptor logCaptor = LogCaptor.forLoggerName("teku-status-log", Level.INFO);

  @AfterEach
  void tearDown() {
    logCaptor.close();
  }

  @Test
  void shouldLogTheStatusOfEachOfAFewNewValidators() {
    addActiveValidators(1);
    logger.onUpdatedValidatorStatuses(Map.copyOf(statuses), false);

    addActiveValidators(2);
    logger.onUpdatedValidatorStatuses(Map.copyOf(statuses), false);

    assertThat(statusLogs())
        .hasSize(3)
        .allMatch(message -> message.endsWith("status is active_ongoing."));
  }

  @Test
  void shouldSummariseManyNewValidators() {
    addActiveValidators(1);
    logger.onUpdatedValidatorStatuses(Map.copyOf(statuses), false);

    addActiveValidators(20);
    logger.onUpdatedValidatorStatuses(Map.copyOf(statuses), false);

    assertThat(statusLogs())
        .hasSize(2)
        .last()
        .isEqualTo("21 validators are in active_ongoing state.");
  }

  private List<String> statusLogs() {
    return logCaptor.getInfoLogs().stream()
        .filter(message -> message.contains("active_ongoing"))
        .toList();
  }

  private void addActiveValidators(final int count) {
    for (int i = 0; i < count; i++) {
      final BLSPublicKey publicKey = dataStructureUtil.randomPublicKey();
      validators.addValidator(new Validator(publicKey, NO_OP_SIGNER, Optional::empty));
      statuses.put(publicKey, ValidatorStatus.active_ongoing);
    }
  }
}
