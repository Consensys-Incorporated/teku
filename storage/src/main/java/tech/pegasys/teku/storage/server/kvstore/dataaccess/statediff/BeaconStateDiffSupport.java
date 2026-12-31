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

package tech.pegasys.teku.storage.server.kvstore.dataaccess.statediff;

import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.ints.IntSets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import tech.pegasys.teku.infrastructure.ssz.schema.SszFieldName;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffApplier;
import tech.pegasys.teku.infrastructure.statediff.TreeDiffer;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconStateSchema;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.common.BeaconStateFields;

/**
 * Binds the generic tree diff engine to beacon states: picks the state schema in effect at a slot,
 * the fields stored as uint64 element deltas ({@code balances} and, from Altair, {@code
 * inactivity_scores}) and the fields checked for elements that moved towards the front: from
 * Electra the pending deposits, partial withdrawals and consolidations, and from Gloas the builder
 * pending withdrawals and the PTC window.
 *
 * <p>Callers diff {@code state.getBackingNode()} trees and rebuild states with {@code
 * schema.createFromBackingNode(tree)}. Diffs require the same state schema. To keep each chain
 * within one milestone, callers start a new chain with a snapshot when the base is from another
 * milestone (see {@link #sameMilestone}), even if both milestones share a schema.
 *
 * <p>Differs and appliers are memoized per milestone. An applier takes the supernode source of each
 * application as an argument, so one serves every reader.
 */
class BeaconStateDiffSupport {

  /**
   * The fields stored as uint64 element deltas. Part of the stored format, not a hint: a chain that
   * holds the deltas of a field rejects a later node that stores the field any other way. Adding a
   * field is compatible with the nodes already stored. Removing one is not: every node written
   * after the removal on top of a node written before it could not be read. Any change of values is
   * stored correctly, only in more bytes the less the values resemble those of the base. A field
   * listed here has to be a uint64 list in every milestone that has it, which the differ of the
   * milestone checks when it is first built.
   */
  private static final SszFieldName[] DELTA_FIELDS = {
    BeaconStateFields.BALANCES, BeaconStateFields.INACTIVITY_SCORES
  };

  /**
   * The fields the differ checks for elements that moved towards the front (see {@link
   * TreeDiffer}). Listed are the queues the state transition only takes elements off the front of
   * and appends to, and the PTC window, a vector whose slots move an epoch towards the front each
   * epoch. In all of them an element is not changed while it waits, which the check needs, and an
   * element is large against the copy that replaces it: a pending deposit is several leaves, a slot
   * of the PTC window 128. Without the declaration every node rewrites the whole field whenever its
   * front moved.
   *
   * <p>Ring buffers ({@code block_roots}, {@code state_roots}, {@code randao_mixes}, {@code
   * slashings}) are not listed: they are written in place and move nothing.
   *
   * <p>A hint only: it changes how a diff is found, never what reading one takes. A field found
   * shifted is stored as copies of the base's elements, which are entries any reader applies, each
   * written only for an element found equal to one of the base; a field that changed in any other
   * way is stored as if it were not listed. Fields can be added and removed freely, and nodes
   * written with different lists form one chain. A field listed here has to be a list or vector
   * with a tree node per element in every milestone that has it, which the differ of the milestone
   * checks when it is first built.
   */
  private static final SszFieldName[] FRONT_SHIFT_FIELDS = {
    BeaconStateFields.PENDING_DEPOSITS,
    BeaconStateFields.PENDING_VALIDATOR_DEPOSITS,
    BeaconStateFields.PENDING_PARTIAL_WITHDRAWALS,
    BeaconStateFields.PENDING_CONSOLIDATIONS,
    BeaconStateFields.BUILDER_PENDING_WITHDRAWALS,
    // Not BUILDER_PENDING_PAYMENTS, although it moves an epoch towards the front like the PTC
    // window: block processing writes a payment into its slot and attestations add to its weight
    // while the slot is in the window, so the entries that moved never equal those of the base,
    // no shift is found and the field would be diffed as if it were not listed
    BeaconStateFields.PTC_WINDOW
  };

  private final Spec spec;
  private final Map<SpecMilestone, TreeDiffer> differs = new ConcurrentHashMap<>();
  private final Map<SpecMilestone, TreeDiffApplier> appliers = new ConcurrentHashMap<>();

  BeaconStateDiffSupport(final Spec spec) {
    this.spec = spec;
  }

  TreeDiffer differFor(final UInt64 slot) {
    return differs.computeIfAbsent(
        milestoneAt(slot),
        milestone -> {
          final BeaconStateSchema<?, ?> schema = schemaFor(slot);
          return new TreeDiffer(schema, deltaFieldIndices(schema), frontShiftFieldIndices(schema));
        });
  }

  TreeDiffApplier applierFor(final UInt64 slot) {
    return appliers.computeIfAbsent(
        milestoneAt(slot), milestone -> new TreeDiffApplier(schemaFor(slot)));
  }

  BeaconStateSchema<?, ?> schemaFor(final UInt64 slot) {
    return spec.atSlot(slot).getSchemaDefinitions().getBeaconStateSchema();
  }

  private IntSet deltaFieldIndices(final BeaconStateSchema<?, ?> schema) {
    return fieldIndices(schema, DELTA_FIELDS);
  }

  IntSet frontShiftFieldIndices(final BeaconStateSchema<?, ?> schema) {
    return fieldIndices(schema, FRONT_SHIFT_FIELDS);
  }

  /**
   * The indices of those of {@code fields} that {@code schema} has. A milestone has neither the
   * fields later ones add nor those it has deprecated.
   */
  private static IntSet fieldIndices(
      final BeaconStateSchema<?, ?> schema, final SszFieldName[] fields) {
    final IntSet indices = new IntOpenHashSet();
    for (final SszFieldName field : fields) {
      final int index = schema.getFieldIndex(field);
      if (index >= 0) {
        indices.add(index);
      }
    }
    return IntSets.unmodifiable(indices);
  }

  boolean sameMilestone(final UInt64 slotA, final UInt64 slotB) {
    return milestoneAt(slotA) == milestoneAt(slotB);
  }

  private SpecMilestone milestoneAt(final UInt64 slot) {
    return spec.atSlot(slot).getMilestone();
  }
}
