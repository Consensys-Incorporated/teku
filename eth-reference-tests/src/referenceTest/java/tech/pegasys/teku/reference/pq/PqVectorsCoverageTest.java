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

import static java.util.stream.Collectors.toSet;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.ethtests.finder.ReferenceTestFinder;
import tech.pegasys.teku.ethtests.finder.TestDefinition;

/**
 * {@link PqVectors} ignores the {@code ssz_static} types listed as pending. Fail if an entry stops
 * naming a type of the vectors, or names one Teku already runs, so that the list only shrinks
 * towards nothing.
 */
class PqVectorsCoverageTest {

  private static List<TestDefinition> pqTests;

  @BeforeAll
  static void findPqTests() throws Exception {
    try (Stream<TestDefinition> tests = ReferenceTestFinder.findReferenceTests()) {
      pqTests = tests.filter(PqVectors::isPq).toList();
    }
  }

  @Test
  void pinsAFullCommit() {
    assertThat(PqVectors.pinnedCommit()).matches("[0-9a-f]{40}");
  }

  @Test
  void everyPendingSszTypeHasVectors() {
    // Only judge the list when PQ ssz_static vectors were loaded: the release archives have none
    final Set<String> sszTypes =
        pqTests.stream()
            .map(TestDefinition::getTestType)
            .filter(testType -> testType.startsWith("ssz_static/"))
            .collect(toSet());
    if (sszTypes.isEmpty()) {
      return;
    }
    assertThat(PqVectors.PENDING_SSZ_TYPES)
        .describedAs("stale entries in PqVectors.PENDING_SSZ_TYPES")
        .allMatch(sszTypes::contains);
  }

  @Test
  void noPendingSszTypeHasAnExecutor() {
    assertThat(PqVectors.PENDING_SSZ_TYPES)
        .describedAs("types of PqVectors.TEST_TYPES still listed as pending")
        .noneMatch(PqVectors.TEST_TYPES::containsKey);
  }
}
