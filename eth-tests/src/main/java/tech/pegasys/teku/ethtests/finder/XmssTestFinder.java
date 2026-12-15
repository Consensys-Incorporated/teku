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

package tech.pegasys.teku.ethtests.finder;

import static tech.pegasys.teku.ethtests.finder.ReferenceTestFinder.unchecked;

import com.google.errorprone.annotations.MustBeClosed;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

/**
 * Finds the PQ {@code xmss} general tests, {@code general/pq/xmss/<handler>/xmss/<case>/data.yaml}
 * (consensus-specs tests/formats/xmss), as test type {@code xmss/<handler>}.
 */
@SuppressWarnings("MustBeClosedChecker")
public class XmssTestFinder implements TestFinder {

  public static final String XMSS_DATA_FILE = "data.yaml";

  @Override
  @MustBeClosed
  public Stream<TestDefinition> findTests(
      final String fork, final String config, final Path testRoot) throws IOException {
    final Path xmssTestDir = testRoot.resolve("xmss");
    if (!Files.exists(xmssTestDir)) {
      return Stream.empty();
    }
    return Files.list(xmssTestDir)
        .flatMap(unchecked(dir -> findXmssTests(fork, config, testRoot, dir)));
  }

  @MustBeClosed
  private Stream<TestDefinition> findXmssTests(
      final String fork, final String config, final Path testRoot, final Path testCategoryDir)
      throws IOException {
    final String testType = testRoot.relativize(testCategoryDir).toString();
    return Files.walk(testCategoryDir)
        .filter(path -> Files.exists(path.resolve(XMSS_DATA_FILE)))
        .map(
            testDir ->
                new TestDefinition(
                    fork,
                    config,
                    testType,
                    testCategoryDir.relativize(testDir).toString(),
                    testRoot.relativize(testDir).toString()));
  }
}
