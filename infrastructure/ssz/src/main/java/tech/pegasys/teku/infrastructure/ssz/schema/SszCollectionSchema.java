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

package tech.pegasys.teku.infrastructure.ssz.schema;

import static com.google.common.base.Preconditions.checkArgument;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collector;
import java.util.stream.Collectors;
import tech.pegasys.teku.infrastructure.ssz.SszCollection;
import tech.pegasys.teku.infrastructure.ssz.SszData;
import tech.pegasys.teku.infrastructure.ssz.SszMutableComposite;
import tech.pegasys.teku.infrastructure.ssz.tree.SszNodeTemplate;
import tech.pegasys.teku.infrastructure.ssz.tree.SszSuperNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNode;
import tech.pegasys.teku.infrastructure.ssz.tree.TreeNodeStore;

public interface SszCollectionSchema<
        SszElementT extends SszData, SszCollectionT extends SszCollection<SszElementT>>
    extends SszCompositeSchema<SszCollectionT> {

  SszSchema<SszElementT> getElementSchema();

  /**
   * How the trees built by this schema hold their elements in supernodes, or empty when they never
   * do.
   */
  default Optional<SszSuperNodeLayout> getSuperNodeLayout() {
    return Optional.empty();
  }

  /**
   * The template of one element as packed into the {@link SszSuperNode}s of this collection's tree.
   * It describes a single element of fixed size and does not say that the collection uses
   * supernodes, which is what {@link #getSuperNodeLayout()} tells: a collection without a layout,
   * such as one of basic values packed into chunks, has a template all the same. The collection
   * schema implementations memoize it; this default builds a new one per call.
   *
   * @throws IllegalArgumentException if the elements are not of fixed size
   */
  default SszNodeTemplate getSupernodeElementTemplate() {
    return SszNodeTemplate.createFromType(getElementSchema());
  }

  @Override
  default void storeChildNode(
      final TreeNodeStore nodeStore,
      final int maxBranchLevelsSkipped,
      final long gIndex,
      final TreeNode node) {
    getElementSchema().storeBackingNodes(nodeStore, maxBranchLevelsSkipped, gIndex, node);
  }

  @SuppressWarnings("unchecked")
  default SszCollectionT of(final SszElementT... elements) {
    return createFromElements(List.of(elements));
  }

  default SszCollectionT createFromElements(final List<? extends SszElementT> elements) {
    return createFromBackingNode(createTreeFromElements(elements));
  }

  default TreeNode createTreeFromElements(final List<? extends SszElementT> elements) {
    // https://github.com/Consensys-Incorporated/teku/issues/9035
    // This is a generic implementation which works for both Vector and List but it potentially
    // could do better if construct the tree directly in List/Vector subclasses
    checkArgument(
        elements.size() <= getMaxLength(),
        "Too many elements for this collection type (element type: %s, max length %s, size %s)",
        !elements.isEmpty() ? elements.getFirst().getClass().getName() : "UNKNOWN",
        getMaxLength(),
        elements.size());
    SszMutableComposite<SszElementT> writableCopy = getDefault().createWritableCopy();
    int idx = 0;
    for (SszElementT element : elements) {
      writableCopy.set(idx++, element);
    }
    return writableCopy.commitChanges().getBackingNode();
  }

  default Collector<SszElementT, ?, SszCollectionT> collector() {
    return Collectors.collectingAndThen(Collectors.<SszElementT>toList(), this::createFromElements);
  }
}
