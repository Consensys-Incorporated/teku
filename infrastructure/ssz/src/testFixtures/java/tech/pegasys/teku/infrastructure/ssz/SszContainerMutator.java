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

package tech.pegasys.teku.infrastructure.ssz;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import tech.pegasys.teku.infrastructure.ssz.schema.SszCollectionSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszContainerSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszListSchema;
import tech.pegasys.teku.infrastructure.ssz.schema.SszSchema;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;

/**
 * Random changes to an SSZ container that are driven by its schema alone: a change picks a field
 * among those the schema has and takes every new value from a donor, another container of the same
 * schema. No field is named, so a container gets every one of its fields changed, a field a later
 * schema adds is changed as soon as it exists, and a field a progressive container has deprecated,
 * which its schema no longer lists, is left alone.
 *
 * <p>A changed field is put into the tree of the container at the generalized index its schema
 * gives, so the result shares every untouched subtree with the original, as a state does with the
 * one it was derived from. Elements are changed through the mutable view of their collection where
 * it has one, for the same reason. Every choice is drawn from the caller's random source.
 *
 * <p>The changes are made the way the state transition makes them, so that a container and a donor
 * with the trees of a state, as ones read from their SSZ bytes have, give a changed container with
 * the trees of a state:
 *
 * <ul>
 *   <li>a part of an element is made anew from its bytes;
 *   <li>a list is appended to, and its elements are replaced, through its mutable view, which keeps
 *       a list that is packed into supernodes packed;
 *   <li>only a list that is not packed is truncated or shifted, by building it again from its
 *       elements, as the epoch transition builds its queues;
 *   <li>a whole field comes from the same field of the donor or from a field of an equal schema,
 *       neither of them packed.
 * </ul>
 */
public final class SszContainerMutator {

  private SszContainerMutator() {}

  /**
   * One change of a random kind to a random field of {@code container}: most often a few elements
   * of a collection or a field of a container changed in place, else the field replaced as a whole,
   * given the content of another field of the same schema, a list truncated or appended to, or one
   * of {@code frontShiftFields} moved towards its front.
   *
   * @param donor a container of the same schema, the source of new values
   * @param frontShiftFields indices of the list and vector fields to move, possibly none
   */
  public static <C extends SszContainer> C mutate(
      final C container, final C donor, final List<Integer> frontShiftFields, final Random rng) {
    final int field = rng.nextInt(container.getSchema().getFieldsCount());
    return switch (rng.nextInt(8)) {
      case 0 -> replaceField(container, donor, field);
      case 1 -> copyFromFieldOfSameSchema(container, donor, field, rng);
      case 2 -> resizeList(container, donor, field, rng);
      case 3 ->
          frontShiftFields.isEmpty()
              ? changeInPlace(container, donor, field, rng)
              : shiftFront(
                  container,
                  donor,
                  frontShiftFields.get(rng.nextInt(frontShiftFields.size())),
                  rng);
      default -> changeInPlace(container, donor, field, rng);
    };
  }

  /** Gives {@code field} the value it has in {@code donor}. */
  private static <C extends SszContainer> C replaceField(
      final C container, final C donor, final int field) {
    return withField(container, field, donor.get(field));
  }

  /**
   * Gives {@code field} the value another field of the same schema has in {@code container}, as a
   * rotation of two lists does. Replaces it from {@code donor} when no other field has its schema.
   */
  private static <C extends SszContainer> C copyFromFieldOfSameSchema(
      final C container, final C donor, final int field, final Random rng) {
    final SszContainerSchema<?> schema = container.getSchema();
    final int[] sources =
        IntStream.range(0, schema.getFieldsCount())
            .filter(
                i ->
                    i != field && sameTrees(schema.getChildSchema(i), schema.getChildSchema(field)))
            .toArray();
    if (sources.length == 0) {
      return replaceField(container, donor, field);
    }
    return withField(container, field, container.get(sources[rng.nextInt(sources.length)]));
  }

  /**
   * Whether a field of one schema can be given the value of a field of the other and keep a tree
   * its own schema makes: the schemas are equal and neither packs its elements into supernodes.
   *
   * <p>Equal schemas are not enough: a list packed into supernodes equals the list of the same
   * elements that is not, and the tree of one is none the other makes. The rule is stricter than it
   * has to be, as two lists packed the same way are left out too: a layout cannot be compared with
   * another.
   *
   * <p>Only the two schemas are looked at, not the schemas below them. Two equal containers or
   * lists whose elements hold lists packed differently pass, and must not be fields of a container
   * given to this class.
   */
  private static boolean sameTrees(final SszSchema<?> schema, final SszSchema<?> other) {
    return schema.equals(other) && !isPacked(schema) && !isPacked(other);
  }

  private static boolean isPacked(final SszSchema<?> schema) {
    return schema instanceof SszCollectionSchema<?, ?> collection
        && collection.getSuperNodeLayout().isPresent();
  }

  /**
   * Changes a part of {@code field}: up to five elements of a collection, each replaced by an
   * element of the same field of {@code donor} or, an element that is a container, given one of
   * that element's fields; one field of a container. Replaces the field as a whole when it has no
   * parts, or is a collection without an element in either container.
   */
  private static <C extends SszContainer> C changeInPlace(
      final C container, final C donor, final int field, final Random rng) {
    final SszData value = container.get(field);
    if (value instanceof SszContainer) {
      return withField(container, field, withOneFieldOf(value, donor.get(field), rng));
    }
    if (!(value instanceof SszCollection<?> elements)
        || elements.isEmpty()
        || !(donor.get(field) instanceof SszCollection<?> donorElements)
        || donorElements.isEmpty()) {
      return replaceField(container, donor, field);
    }
    final int changes = rng.nextInt(5) + 1;
    if (elements.isWritableSupported()) {
      @SuppressWarnings("unchecked")
      final SszMutableComposite<SszData> writable =
          ((SszComposite<SszData>) elements).createWritableCopy();
      for (int i = 0; i < changes; i++) {
        final int index = rng.nextInt(elements.size());
        writable.set(index, changedElement(elements.get(index), donorElements, rng));
      }
      return withField(container, field, writable.commitChanges());
    }
    final List<SszData> changed = new ArrayList<>(elements.asList());
    for (int i = 0; i < changes; i++) {
      final int index = rng.nextInt(changed.size());
      changed.set(index, changedElement(changed.get(index), donorElements, rng));
    }
    return withField(container, field, collectionOf(container, field, changed));
  }

  /**
   * Appends up to three elements of the same field of {@code donor} to the list {@code field}, or,
   * half of the time and only when the list is not packed into supernodes, truncates it to a random
   * length. A packed list only grows, as the validators do. Changes the field in place instead when
   * it is no list.
   */
  private static <C extends SszContainer> C resizeList(
      final C container, final C donor, final int field, final Random rng) {
    if (!(container.getSchema().getChildSchema(field) instanceof SszListSchema<?, ?> listSchema)
        || !(container.get(field) instanceof SszCollection<?> elements)) {
      return changeInPlace(container, donor, field, rng);
    }
    if (listSchema.getSuperNodeLayout().isEmpty() && rng.nextBoolean()) {
      final List<SszData> truncated = new ArrayList<>(elements.asList());
      truncated.subList(rng.nextInt(truncated.size() + 1), truncated.size()).clear();
      return withField(container, field, collectionOf(container, field, truncated));
    }
    final List<SszData> added = new ArrayList<>();
    append(
        added, donor, field, rng.nextInt(3) + 1, listSchema.getMaxLength() - elements.size(), rng);
    if (elements.isWritableSupported()) {
      @SuppressWarnings("unchecked")
      final SszMutableList<SszData> writable = ((SszList<SszData>) elements).createWritableCopy();
      added.forEach(writable::append);
      return withField(container, field, writable.commitChanges());
    }
    final List<SszData> appended = new ArrayList<>(elements.asList());
    appended.addAll(added);
    return withField(container, field, collectionOf(container, field, appended));
  }

  /**
   * Moves the elements of the list or vector {@code field} towards its front, as a queue or a
   * window does. A list loses any number of its first elements, all of them included, and gets up
   * to three appended. A vector loses at least one, the others move down and the end is filled
   * again. New elements come from the same field of {@code donor}. One time in eight an element
   * left is replaced as well, which a queue or window does not do and which a differ must not take
   * for a shift.
   */
  public static <C extends SszContainer> C shiftFront(
      final C container, final C donor, final int field, final Random rng) {
    if (!(container.get(field) instanceof SszCollection<?> elements)) {
      return changeInPlace(container, donor, field, rng);
    }
    final List<SszData> shifted = new ArrayList<>(elements.asList());
    final int length = shifted.size();
    if (container.getSchema().getChildSchema(field) instanceof SszListSchema<?, ?> listSchema) {
      shifted.subList(0, rng.nextInt(length + 1)).clear();
      replaceOneSometimes(shifted, donor, field, rng);
      append(shifted, donor, field, rng.nextInt(4), listSchema.getMaxLength(), rng);
    } else {
      shifted.subList(0, rng.nextInt(length) + 1).clear();
      replaceOneSometimes(shifted, donor, field, rng);
      append(shifted, donor, field, length - shifted.size(), length, rng);
    }
    // As the state transition does: the elements left and the new ones in a collection of their own
    return withField(container, field, collectionOf(container, field, shifted));
  }

  private static SszData changedElement(
      final SszData element, final SszCollection<?> donorElements, final Random rng) {
    final SszData donorElement = donorElements.get(rng.nextInt(donorElements.size()));
    return element instanceof SszContainer && rng.nextBoolean()
        ? withOneFieldOf(element, donorElement, rng)
        : unpackElement(donorElement);
  }

  private static SszData withOneFieldOf(
      final SszData container, final SszData donor, final Random rng) {
    final SszContainer target = (SszContainer) container;
    final int fields = target.getSchema().getFieldsCount();
    if (fields == 0) {
      return donor;
    }
    final int field = rng.nextInt(fields);
    return withField(target, field, fromBytes(((SszContainer) donor).get(field)));
  }

  /**
   * {@code value} made anew from its content, as the state transition makes the values it writes,
   * and not the tree it was read from. Read from an element of a list that is packed into
   * supernodes, a value of more than one chunk is a supernode that packs nothing, which a state
   * holds nowhere.
   */
  private static SszData fromBytes(final SszData value) {
    return value.getSchema().sszDeserialize(value.sszSerialize());
  }

  private static SszData unpackElement(final SszData element) {
    if (element.getBackingNode() instanceof SszSuperNode superNode && !superNode.packsElements()) {
      return element.getSchema().createFromBackingNode(superNode.unpacked());
    }
    return element;
  }

  private static void replaceOneSometimes(
      final List<SszData> elements, final SszContainer donor, final int field, final Random rng) {
    if (!elements.isEmpty() && rng.nextInt(8) == 0) {
      final SszCollection<?> donorElements = (SszCollection<?>) donor.get(field);
      if (!donorElements.isEmpty()) {
        elements.set(
            rng.nextInt(elements.size()), donorElements.get(rng.nextInt(donorElements.size())));
      }
    }
  }

  private static void append(
      final List<SszData> elements,
      final SszContainer donor,
      final int field,
      final int count,
      final long maxLength,
      final Random rng) {
    final SszCollection<?> donorElements = (SszCollection<?>) donor.get(field);
    if (donorElements.isEmpty()) {
      return;
    }
    for (int i = 0; i < count && elements.size() < maxLength; i++) {
      elements.add(unpackElement(donorElements.get(rng.nextInt(donorElements.size()))));
    }
  }

  @SuppressWarnings("unchecked")
  private static SszData collectionOf(
      final SszContainer container, final int field, final List<SszData> elements) {
    return ((SszCollectionSchema<SszData, ?>) container.getSchema().getChildSchema(field))
        .createFromElements(elements);
  }

  @SuppressWarnings("unchecked")
  private static <C extends SszContainer> C withField(
      final C container, final int field, final SszData value) {
    final SszContainerSchema<?> schema = container.getSchema();
    return (C)
        schema.createFromBackingNode(
            container
                .getBackingNode()
                .updated(schema.getChildGeneralizedIndex(field), value.getBackingNode()));
  }
}
