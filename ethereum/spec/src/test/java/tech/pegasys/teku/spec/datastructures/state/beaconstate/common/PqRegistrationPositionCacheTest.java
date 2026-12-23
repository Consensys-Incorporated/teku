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

package tech.pegasys.teku.spec.datastructures.state.beaconstate.common;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.MutableBeaconStateHeze;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.BuilderPqRegistration;
import tech.pegasys.teku.spec.datastructures.state.versions.heze.ValidatorPqRegistration;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class PqRegistrationPositionCacheTest {

  @Test
  void usesSuppliedGetterWithoutRequiringHezeState() {
    final Spec spec = TestSpecFactory.createMinimalPhase0();
    final Validator validator = new DataStructureUtil(spec).randomValidator();
    final BeaconState state =
        spec.getGenesisSchemaDefinitions()
            .getBeaconStateSchema()
            .getDefault()
            .updated(s -> s.getValidators().append(validator));
    final PqRegistrationPositionCache<BLSPublicKey, Validator> cache =
        new PqRegistrationPositionCache<>(BeaconState::getValidators, Validator::getPublicKey);

    assertThat(cache.getPosition(state, validator.getPublicKey())).contains(0);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cacheContexts")
  <K, R extends SszData> void cachesAllPositionsAndMissingEntries(
      final CacheContext<K, R> context) {
    final BeaconStateHeze observed = spy(context.state());

    assertThat(context.cache().getPosition(observed, context.missingKey())).isEmpty();
    clearInvocations(observed);

    assertThat(context.cache().getPosition(observed, context.firstKey())).contains(0);
    assertThat(context.cache().getPosition(observed, context.secondKey())).contains(1);
    assertThat(context.cache().getPosition(observed, context.anotherMissingKey())).isEmpty();
    verifyNoInteractions(observed);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cacheContexts")
  <K, R extends SszData> void remembersAnEmptyListHasBeenScanned(final CacheContext<K, R> context) {
    final BeaconStateHeze observed = spy(context.emptyState());
    assertThat(context.cache().getPosition(observed, context.firstKey())).isEmpty();
    clearInvocations(observed);

    assertThat(context.cache().getPosition(observed, context.secondKey())).isEmpty();

    verifyNoInteractions(observed);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cacheContexts")
  <K, R extends SszData> void copyDoesNotShareInvalidationsOrUpdates(
      final CacheContext<K, R> context) {
    assertThat(context.cache().getPosition(context.state(), context.firstKey())).contains(0);
    final PqRegistrationPositionCache<K, R> copy = context.cache().copy();

    copy.invalidate();
    assertThat(copy.getPosition(context.reorderedState(), context.firstKey())).contains(1);
    assertThat(context.cache().getPosition(context.state(), context.firstKey())).contains(0);
    context.cache().invalidate();
    assertThat(copy.getPosition(context.reorderedState(), context.secondKey())).contains(0);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cacheContexts")
  <K, R extends SszData> void copiesUninitializedCachesIndependently(
      final CacheContext<K, R> context) {
    final PqRegistrationPositionCache<K, R> copy = context.cache().copy();

    assertThat(context.cache().getPosition(context.state(), context.firstKey())).contains(0);
    assertThat(copy.getPosition(context.reorderedState(), context.firstKey())).contains(1);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cacheContexts")
  <K, R extends SszData> void copiesInitializedEmptyCacheWithoutRescanning(
      final CacheContext<K, R> context) {
    context.cache().setPositions(Map.of());
    final PqRegistrationPositionCache<K, R> copy = context.cache().copy();
    final BeaconStateHeze observed = spy(context.state());

    assertThat(copy.getPosition(observed, context.firstKey())).isEmpty();

    verifyNoInteractions(observed);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cacheContexts")
  <K, R extends SszData> void invalidatesInitializedEmptyCache(final CacheContext<K, R> context) {
    context.cache().setPositions(Map.of());

    context.cache().invalidate();

    assertThat(context.cache().getPosition(context.state(), context.firstKey())).contains(0);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cacheContexts")
  <K, R extends SszData> void defensivelyCopiesPublishedPositions(
      final CacheContext<K, R> context) {
    final Map<K, Integer> positions =
        new HashMap<>(Map.of(context.firstKey(), 0, context.secondKey(), 1));
    context.cache().setPositions(positions);
    positions.clear();

    assertThat(context.cache().getPosition(context.state(), context.firstKey())).contains(0);
    assertThat(context.cache().getPosition(context.state(), context.secondKey())).contains(1);
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("cacheContexts")
  <K, R extends SszData> void noOpDoesNotRetainPositions(final CacheContext<K, R> context) {
    context.noOp().setPositions(Map.of(context.firstKey(), 100));

    assertThat(context.noOp().getPosition(context.state(), context.firstKey())).contains(0);
    assertThat(context.noOp().getPosition(context.reorderedState(), context.firstKey()))
        .contains(1);
    assertThat(context.noOp().copy()).isSameAs(context.noOp());
  }

  private static Stream<CacheContext<?, ?>> cacheContexts() {
    final Spec spec = TestSpecFactory.createMinimalHeze();
    final TransitionCaches caches = TransitionCaches.createNewEmpty();
    final TransitionCaches noOpCaches = TransitionCaches.getNoOp();
    final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
    final SchemaDefinitionsHeze schemas =
        SchemaDefinitionsHeze.required(spec.getGenesisSchemaDefinitions());
    final BeaconStateHeze empty =
        BeaconStateHeze.required(schemas.getBeaconStateSchema().getDefault());
    final ValidatorPqRegistration firstValidator =
        schemas
            .getValidatorPqRegistrationSchema()
            .create(
                UInt64.valueOf(7),
                schemas.getValidatorPqRegistrationSchema().getDefault().getPqData(),
                UInt64.valueOf(7),
                0,
                UInt64.ZERO);
    final ValidatorPqRegistration secondValidator =
        schemas
            .getValidatorPqRegistrationSchema()
            .create(
                UInt64.valueOf(3), firstValidator.getPqData(), UInt64.valueOf(3), 0, UInt64.ZERO);
    final BeaconStateHeze validatorState =
        BeaconStateHeze.required(
            empty.updated(
                s ->
                    MutableBeaconStateHeze.required(s)
                        .setValidatorPqRegistrations(
                            empty
                                .getValidatorPqRegistrations()
                                .getSchema()
                                .of(firstValidator, secondValidator))));
    final BeaconStateHeze reorderedValidatorState =
        BeaconStateHeze.required(
            empty.updated(
                s ->
                    MutableBeaconStateHeze.required(s)
                        .setValidatorPqRegistrations(
                            empty
                                .getValidatorPqRegistrations()
                                .getSchema()
                                .of(secondValidator, firstValidator))));
    final BuilderPqRegistration firstBuilder =
        schemas
            .getBuilderPqRegistrationSchema()
            .create(dataStructureUtil.randomPublicKey(), Bytes.repeat((byte) 0, 40), UInt64.ZERO);
    final BuilderPqRegistration secondBuilder =
        schemas
            .getBuilderPqRegistrationSchema()
            .create(dataStructureUtil.randomPublicKey(), Bytes.repeat((byte) 0, 40), UInt64.ZERO);
    final BeaconStateHeze builderState =
        BeaconStateHeze.required(
            empty.updated(
                s ->
                    MutableBeaconStateHeze.required(s)
                        .setBuilderPqRegistrations(
                            empty
                                .getBuilderPqRegistrations()
                                .getSchema()
                                .of(firstBuilder, secondBuilder))));
    final BeaconStateHeze reorderedBuilderState =
        BeaconStateHeze.required(
            empty.updated(
                s ->
                    MutableBeaconStateHeze.required(s)
                        .setBuilderPqRegistrations(
                            empty
                                .getBuilderPqRegistrations()
                                .getSchema()
                                .of(secondBuilder, firstBuilder))));
    return Stream.of(
        new CacheContext<>(
            "validators",
            caches.getValidatorPqRegistrationPositionCache(),
            noOpCaches.getValidatorPqRegistrationPositionCache(),
            validatorState,
            reorderedValidatorState,
            empty,
            firstValidator.getValidatorIndex(),
            secondValidator.getValidatorIndex(),
            UInt64.ZERO,
            UInt64.ONE),
        new CacheContext<>(
            "builders",
            caches.getBuilderPqRegistrationPositionCache(),
            noOpCaches.getBuilderPqRegistrationPositionCache(),
            builderState,
            reorderedBuilderState,
            empty,
            firstBuilder.getBuilderPubkey(),
            secondBuilder.getBuilderPubkey(),
            dataStructureUtil.randomPublicKey(),
            dataStructureUtil.randomPublicKey()));
  }

  private record CacheContext<K, R extends SszData>(
      String name,
      PqRegistrationPositionCache<K, R> cache,
      PqRegistrationPositionCache<K, R> noOp,
      BeaconStateHeze state,
      BeaconStateHeze reorderedState,
      BeaconStateHeze emptyState,
      K firstKey,
      K secondKey,
      K missingKey,
      K anotherMissingKey) {
    @Override
    public String toString() {
      return name;
    }
  }
}
