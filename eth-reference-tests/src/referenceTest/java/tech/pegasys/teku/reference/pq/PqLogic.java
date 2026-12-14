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

package tech.pegasys.teku.reference.pq;

import tech.pegasys.teku.infrastructure.time.SystemTimeProvider;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.logic.common.util.BeaconStateUtil;
import tech.pegasys.teku.spec.logic.versions.gloas.util.AttestationUtilGloas;
import tech.pegasys.teku.spec.logic.versions.gloas.util.ValidatorsUtilGloas;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateAccessorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.BeaconStateMutatorsPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq;
import tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch.EpochProcessorPq;
import tech.pegasys.teku.spec.logic.versions.pq.statetransition.epoch.ValidatorStatusFactoryPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsPq;

/**
 * PQ's logic built from a test's config and schemas. The vectors run on it until step F7 of
 * docs/pq-fast/pq-fast-plan.md makes it the spec's logic for PQ, which is Heze's until then.
 */
record PqLogic(ValidatorStatusFactoryPq validatorStatusFactory, EpochProcessorPq epochProcessor) {

  static PqLogic create(final SpecVersion specVersion) {
    final SpecConfigPq config = SpecConfigPq.required(specVersion.getConfig());
    final SchemaDefinitionsPq schemaDefinitions =
        SchemaDefinitionsPq.required(specVersion.getSchemaDefinitions());
    final PredicatesPq predicates = new PredicatesPq(config);
    final MiscHelpersPq miscHelpers = new MiscHelpersPq(config, predicates, schemaDefinitions);
    final BeaconStateAccessorsPq beaconStateAccessors =
        new BeaconStateAccessorsPq(config, schemaDefinitions, predicates, miscHelpers);
    final BeaconStateMutatorsPq beaconStateMutators =
        new BeaconStateMutatorsPq(config, miscHelpers, beaconStateAccessors, schemaDefinitions);
    final ValidatorsUtilGloas validatorsUtil =
        new ValidatorsUtilGloas(config, miscHelpers, beaconStateAccessors);
    final BeaconStateUtil beaconStateUtil =
        new BeaconStateUtil(config, predicates, miscHelpers, beaconStateAccessors);
    final AttestationUtilGloas attestationUtil =
        new AttestationUtilGloas(config, schemaDefinitions, beaconStateAccessors, miscHelpers);
    final ValidatorStatusFactoryPq validatorStatusFactory =
        new ValidatorStatusFactoryPq(
            config,
            beaconStateUtil,
            attestationUtil,
            predicates,
            miscHelpers,
            beaconStateAccessors);
    final EpochProcessorPq epochProcessor =
        new EpochProcessorPq(
            config,
            miscHelpers,
            beaconStateAccessors,
            beaconStateMutators,
            validatorsUtil,
            beaconStateUtil,
            validatorStatusFactory,
            schemaDefinitions,
            new SystemTimeProvider());
    return new PqLogic(validatorStatusFactory, epochProcessor);
  }
}
