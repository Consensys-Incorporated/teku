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

package tech.pegasys.teku.cli.slashingprotection;

import java.util.List;
import java.util.Set;
import picocli.CommandLine.Help.Visibility;
import picocli.CommandLine.IModelTransformer;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;

/**
 * Adapts the options the import command gets from shared option classes: hides the ones it never
 * reads, and describes --network as the network the data is imported for.
 *
 * <p>Hidden options are still accepted, so a config file written for the validator client can be
 * reused.
 */
public class ImportOptionsTransformer implements IModelTransformer {
  static final Set<String> UNUSED_OPTIONS =
      Set.of("--ignore-weak-subjectivity-period-enabled", "--eth1-deposit-contract-address");

  static final String NETWORK_DESCRIPTION =
      "Network the slashing protection data is imported for: a network name, or a network config"
          + " file or URL. Without --network or --genesis-validators-root, an interchange with a"
          + " genesis validators root is checked against mainnet, and one without a root is"
          + " imported without a network check.";

  @Override
  public CommandSpec transform(final CommandSpec commandSpec) {
    for (final OptionSpec option : List.copyOf(commandSpec.options())) {
      if (option.longestName().equals("--network")) {
        commandSpec.remove(option);
        // mainnet is not assumed for every interchange when no network is set, see the description
        commandSpec.addOption(
            option.toBuilder()
                .description(NETWORK_DESCRIPTION)
                .showDefaultValue(Visibility.NEVER)
                .build());
      }
    }
    return HideUnusedRepairOptions.hideOptions(commandSpec, UNUSED_OPTIONS);
  }
}
