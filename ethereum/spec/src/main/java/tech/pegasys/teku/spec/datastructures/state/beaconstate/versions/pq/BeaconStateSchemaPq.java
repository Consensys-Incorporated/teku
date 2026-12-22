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

package tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.pq;

import static com.google.common.base.Preconditions.checkArgument;

import com.google.common.annotations.VisibleForTesting;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszPrimitiveSchemas;
import tech.pegasys.teku.infrastructure.ssz.schema.SszProgressiveListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchemaHints;
import tech.pegasys.teku.infrastructure.ssz.sos.SszField;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.spec.config.SpecConfigPq;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateCache;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateSchema;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.common.BeaconStateFields;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.common.SlotCaches;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.gloas.BeaconStateSchemaGloas;
import tech.pegasys.teku.spec.datastructures.state.versions.gloas.PayloadTimelinessCommitteeWindowSchema;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.AttestingSetsSchema;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPreregistration;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPreregistration;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;

/**
 * The PQ {@code BeaconState}: a progressive container 53 slots wide. It drops the eth1 fields
 * (slots 8-10, EIP-8015), the sync committees (22-23, EIP-8530), {@code
 * deposit_requests_start_index} (28, EIP-8015) and Heze's PQ registrations (46-47, 50), keeps every
 * other Gloas field in its slot, swaps in the XMSS-keyed validator and builder, sizes the PTC
 * window with {@code PTC_SIZE_IZAR}, and adds the preregistrations (48-49), the attesting sets (51)
 * and {@code core_entry_balance} (52).
 *
 * <p>It extends the Gloas schema so the Gloas helpers that look up a list schema keep working.
 */
public class BeaconStateSchemaPq extends BeaconStateSchemaGloas {

  public static final int WIDTH = 53;
  public static final Set<Integer> GAPS = Set.of(8, 9, 10, 22, 23, 28, 46, 47, 50);

  public static final int VALIDATOR_PREREGISTRATIONS_FIELD_INDEX = 48;
  public static final int BUILDER_PREREGISTRATIONS_FIELD_INDEX = 49;
  public static final int ATTESTING_SETS_FIELD_INDEX = 51;
  public static final int CORE_ENTRY_BALANCE_FIELD_INDEX = 52;

  private static final Set<String> REMOVED_FIELD_NAMES =
      Stream.of(
              BeaconStateFields.ETH1_DATA,
              BeaconStateFields.ETH1_DATA_VOTES,
              BeaconStateFields.ETH1_DEPOSIT_INDEX,
              BeaconStateFields.CURRENT_SYNC_COMMITTEE,
              BeaconStateFields.NEXT_SYNC_COMMITTEE,
              BeaconStateFields.DEPOSIT_REQUESTS_START_INDEX)
          .map(BeaconStateFields::getSszFieldName)
          .collect(Collectors.toSet());

  @VisibleForTesting
  BeaconStateSchemaPq(final SpecConfigPq specConfig, final SchemaRegistry schemaRegistry) {
    super("BeaconStatePq", activeFields(), getFields(specConfig, schemaRegistry));
  }

  private static boolean[] activeFields() {
    final boolean[] activeFields = new boolean[WIDTH];
    for (int slot = 0; slot < WIDTH; slot++) {
      activeFields[slot] = !GAPS.contains(slot);
    }
    return activeFields;
  }

  private static List<SszField> getFields(
      final SpecConfigPq specConfig, final SchemaRegistry schemaRegistry) {
    final Map<String, Supplier<SszSchema<?>>> replacedSchemas =
        Map.of(
            BeaconStateFields.VALIDATORS.getSszFieldName(),
            () ->
                SszProgressiveListSchema.create(
                    ValidatorPq.SSZ_SCHEMA, SszSchemaHints.sszSuperNode(8)),
            BeaconStateFields.BUILDERS.getSszFieldName(),
            () -> SszProgressiveListSchema.create(BuilderPq.SSZ_SCHEMA),
            BeaconStateFields.PTC_WINDOW.getSszFieldName(),
            () ->
                new PayloadTimelinessCommitteeWindowSchema(
                    specConfig, specConfig.getPtcSizeIzar()));

    final Stream<SszField> keptFields =
        getAllFields(specConfig, schemaRegistry).stream()
            .filter(field -> !REMOVED_FIELD_NAMES.contains(field.getName()))
            .map(
                field -> {
                  final Supplier<SszSchema<?>> replacedSchema =
                      replacedSchemas.get(field.getName());
                  return replacedSchema == null
                      ? field
                      : new SszField(field.getIndex(), field.getName(), replacedSchema);
                });

    final Stream<SszField> newFields =
        Stream.of(
            new SszField(
                VALIDATOR_PREREGISTRATIONS_FIELD_INDEX,
                BeaconStateFields.VALIDATOR_PREREGISTRATIONS,
                () -> SszProgressiveListSchema.create(ValidatorPreregistration.SSZ_SCHEMA)),
            new SszField(
                BUILDER_PREREGISTRATIONS_FIELD_INDEX,
                BeaconStateFields.BUILDER_PREREGISTRATIONS,
                () -> SszProgressiveListSchema.create(BuilderPreregistration.SSZ_SCHEMA)),
            new SszField(
                ATTESTING_SETS_FIELD_INDEX,
                BeaconStateFields.ATTESTING_SETS,
                () -> new AttestingSetsSchema(specConfig)),
            new SszField(
                CORE_ENTRY_BALANCE_FIELD_INDEX,
                BeaconStateFields.CORE_ENTRY_BALANCE,
                () -> SszPrimitiveSchemas.UINT64_SCHEMA));

    return Stream.concat(keptFields, newFields)
        .sorted(Comparator.comparingInt(SszField::getIndex))
        .toList();
  }

  @SuppressWarnings("unchecked")
  public SszListSchema<ValidatorPreregistration, ?> getValidatorPreregistrationsSchema() {
    return (SszListSchema<ValidatorPreregistration, ?>)
        getChildSchema(getFieldIndex(BeaconStateFields.VALIDATOR_PREREGISTRATIONS));
  }

  @SuppressWarnings("unchecked")
  public SszListSchema<BuilderPreregistration, ?> getBuilderPreregistrationsSchema() {
    return (SszListSchema<BuilderPreregistration, ?>)
        getChildSchema(getFieldIndex(BeaconStateFields.BUILDER_PREREGISTRATIONS));
  }

  public AttestingSetsSchema getAttestingSetsSchema() {
    return (AttestingSetsSchema) getChildSchema(getFieldIndex(BeaconStateFields.ATTESTING_SETS));
  }

  @Override
  public MutableBeaconStatePq createBuilder() {
    return new MutableBeaconStatePqImpl(createEmptyBeaconStateImpl(), true);
  }

  public static BeaconStateSchemaPq create(
      final SpecConfigPq specConfig, final SchemaRegistry schemaRegistry) {
    return new BeaconStateSchemaPq(specConfig, schemaRegistry);
  }

  public static BeaconStateSchemaPq required(final BeaconStateSchema<?, ?> schema) {
    checkArgument(
        schema instanceof BeaconStateSchemaPq,
        "Expected a BeaconStateSchemaPq but was %s",
        schema.getClass());
    return (BeaconStateSchemaPq) schema;
  }

  @Override
  public BeaconStatePq createEmpty() {
    return createEmptyBeaconStateImpl();
  }

  @Override
  public BeaconStatePq createEmptyWithTransitionCachesFrom(final BeaconState sourceState) {
    return new BeaconStatePqImpl(
        this,
        BeaconStateCache.getTransitionCaches(sourceState).copy(),
        SlotCaches.createNewEmpty());
  }

  private BeaconStatePqImpl createEmptyBeaconStateImpl() {
    return new BeaconStatePqImpl(this);
  }

  @Override
  public BeaconStatePq createFromBackingNode(final TreeNode node) {
    return new BeaconStatePqImpl(this, node);
  }
}
