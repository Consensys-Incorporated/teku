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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.infrastructure.time.StubTimeProvider;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.ValidatorConfig;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;
import tech.pegasys.teku.validator.client.loader.ValidatorLoader;

class ValidatorClientServicePqTest {

  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createMinimalPq());
  private final StubTimeProvider timeProvider = StubTimeProvider.withTimeInSeconds(0);
  private final StubAsyncRunner asyncRunner = new StubAsyncRunner(timeProvider);
  private final ValidatorLoader validatorLoader = mock(ValidatorLoader.class);

  @Test
  void refusesAnExternalSignerOnAPqNetwork() throws Exception {
    final ValidatorConfig config =
        ValidatorConfig.builder()
            .validatorExternalSignerPublicKeySources(
                List.of(dataStructureUtil.randomPublicKey().toString()))
            .validatorExternalSignerUrl(URI.create("http://localhost:9000").toURL())
            .build();

    assertThatThrownBy(
            () ->
                ValidatorClientService.checkNoExternalSignerOnPq(
                    TestSpecFactory.createMinimalPq(), config))
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("external signer");
    assertThatCode(
            () ->
                ValidatorClientService.checkNoExternalSignerOnPq(
                    TestSpecFactory.createMinimalHeze(), config))
        .doesNotThrowAnyException();
  }

  @Test
  void refusesARemoteBeaconNodeOnAPqNetwork() {
    final ValidatorConfig remote =
        ValidatorConfig.builder()
            .beaconNodeApiEndpoints(List.of(URI.create("http://localhost:5051")))
            .build();
    final ValidatorConfig sentries =
        ValidatorConfig.builder().sentryNodeConfigurationFile("sentries.json").build();

    for (final ValidatorConfig config : List.of(remote, sentries)) {
      assertThatThrownBy(
              () ->
                  ValidatorClientService.checkInProcessBeaconNodeOnPq(
                      TestSpecFactory.createMinimalPq(), config))
          .isInstanceOf(InvalidConfigurationException.class)
          .hasMessageContaining("must run in the beacon node's process");
      assertThatCode(
              () ->
                  ValidatorClientService.checkInProcessBeaconNodeOnPq(
                      TestSpecFactory.createMinimalHeze(), config))
          .doesNotThrowAnyException();
    }
    assertThatCode(
            () ->
                ValidatorClientService.checkInProcessBeaconNodeOnPq(
                    TestSpecFactory.createMinimalPq(), ValidatorConfig.builder().build()))
        .doesNotThrowAnyException();
  }

  @Test
  void startsBeforeAllValidatorsLoadedOnlyOnAPqNetworkWithoutDoppelgangerDetection() {
    final ValidatorConfig config = ValidatorConfig.builder().build();
    final ValidatorConfig detectingDoppelgangers =
        ValidatorConfig.builder().doppelgangerDetectionEnabled(true).build();

    assertThat(
            ValidatorClientService.canStartBeforeAllValidatorsLoaded(
                TestSpecFactory.createMinimalPq(), config))
        .isTrue();
    assertThat(
            ValidatorClientService.canStartBeforeAllValidatorsLoaded(
                TestSpecFactory.createMinimalPq(), detectingDoppelgangers))
        .isFalse();
    assertThat(
            ValidatorClientService.canStartBeforeAllValidatorsLoaded(
                TestSpecFactory.createMinimalHeze(), config))
        .isFalse();
  }

  @Test
  void startsAsSoonAsAllValidatorsHaveLoaded() {
    final SafeFuture<Void> allValidatorsLoaded = new SafeFuture<>();
    final SafeFuture<Void> canStart =
        ValidatorClientService.waitForValidators(allValidatorsLoaded, validatorLoader, asyncRunner);
    assertThat(canStart).isNotDone();

    allValidatorsLoaded.complete(null);

    assertThat(canStart).isCompleted();
    timeProvider.advanceTimeBy(ValidatorClientService.MAX_WAIT_FOR_ALL_VALIDATORS);
    asyncRunner.executeDueActions();
    verifyNoInteractions(validatorLoader);
  }

  @Test
  void startsWithTheValidatorsLoadedOnceItHasWaitedForLongEnough() {
    when(validatorLoader.getOwnedValidators()).thenReturn(new OwnedValidators());
    final SafeFuture<Void> canStart =
        ValidatorClientService.waitForValidators(new SafeFuture<>(), validatorLoader, asyncRunner);

    timeProvider.advanceTimeBy(ValidatorClientService.MAX_WAIT_FOR_ALL_VALIDATORS.minusSeconds(1));
    asyncRunner.executeDueActions();
    assertThat(canStart).isNotDone();

    timeProvider.advanceTimeBySeconds(1);
    asyncRunner.executeDueActions();
    assertThat(canStart).isCompleted();
    verify(validatorLoader).logXmssKeySources();
  }

  @Test
  void doesNotStartWhenAValidatorFailsToLoadWhileWaiting() {
    final SafeFuture<Void> allValidatorsLoaded = new SafeFuture<>();
    final SafeFuture<Void> canStart =
        ValidatorClientService.waitForValidators(allValidatorsLoaded, validatorLoader, asyncRunner);

    allValidatorsLoaded.completeExceptionally(new InvalidConfigurationException("Wrong password"));

    assertThatSafeFuture(canStart)
        .isCompletedExceptionallyWith(InvalidConfigurationException.class)
        .hasMessage("Wrong password");
  }

  @Test
  void acceptsLocalValidatorsOnAPqNetwork() {
    assertThatCode(
            () ->
                ValidatorClientService.checkNoExternalSignerOnPq(
                    TestSpecFactory.createMinimalPq(), ValidatorConfig.builder().build()))
        .doesNotThrowAnyException();
  }
}
