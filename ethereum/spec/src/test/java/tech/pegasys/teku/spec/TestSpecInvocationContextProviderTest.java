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

package tech.pegasys.teku.spec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;

class TestSpecInvocationContextProviderTest {

  @Test
  void allMilestonesStopAtHeze() {
    assertThat(invocationsOf(AllMilestones.class))
        .containsExactlyInAnyOrder(
            "PHASE0 MINIMAL",
            "ALTAIR MINIMAL",
            "BELLATRIX MINIMAL",
            "CAPELLA MINIMAL",
            "DENEB MINIMAL",
            "ELECTRA MINIMAL",
            "FULU MINIMAL",
            "GLOAS MINIMAL",
            "HEZE MINIMAL");
  }

  @Test
  void pqRunsWhenNamed() {
    assertThat(invocationsOf(NamesPq.class))
        .containsExactlyInAnyOrder("HEZE MINIMAL", "IZAR MINIMAL");
  }

  private static List<String> invocationsOf(final Class<?> testClass) {
    final ExtensionContext context = mock(ExtensionContext.class);
    doReturn(testClass).when(context).getRequiredTestClass();
    return new TestSpecInvocationContextProvider()
        .provideTestTemplateInvocationContexts(context)
        .map(invocation -> invocation.getDisplayName(0))
        .toList();
  }

  @TestSpecContext(allMilestones = true, doNotGenerateSpec = true)
  private static class AllMilestones {}

  @TestSpecContext(
      milestone = {SpecMilestone.HEZE, SpecMilestone.IZAR},
      doNotGenerateSpec = true)
  private static class NamesPq {}
}
