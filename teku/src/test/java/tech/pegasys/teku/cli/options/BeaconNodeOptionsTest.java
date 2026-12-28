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

package tech.pegasys.teku.cli.options;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tech.pegasys.teku.cli.AbstractBeaconNodeCommandTest;
import tech.pegasys.teku.config.TekuConfiguration;
import tech.pegasys.teku.statetransition.validation.AttesterSlashingRejection;

class BeaconNodeOptionsTest extends AbstractBeaconNodeCommandTest {

  @Test
  void eventChannelVirtualThreads_shouldDefaultToTrue() {
    final TekuConfiguration config = getTekuConfigurationFromArguments();
    assertThat(config.beaconNodeConfig().eventChannelVirtualThreadsEnabled()).isTrue();
  }

  @Test
  void eventChannelVirtualThreads_shouldBeEnabledWhenSet() {
    final TekuConfiguration config =
        getTekuConfigurationFromArguments("--Xevent-channel-virtual-threads-enabled");
    assertThat(config.beaconNodeConfig().eventChannelVirtualThreadsEnabled()).isTrue();
  }

  @Test
  void eventChannelVirtualThreads_shouldAcceptExplicitTrue() {
    final TekuConfiguration config =
        getTekuConfigurationFromArguments("--Xevent-channel-virtual-threads-enabled=true");
    assertThat(config.beaconNodeConfig().eventChannelVirtualThreadsEnabled()).isTrue();
  }

  @Test
  void eventChannelVirtualThreads_shouldAcceptExplicitFalse() {
    final TekuConfiguration config =
        getTekuConfigurationFromArguments("--Xevent-channel-virtual-threads-enabled=false");
    assertThat(config.beaconNodeConfig().eventChannelVirtualThreadsEnabled()).isFalse();
  }

  @Test
  void rejectAttesterSlashings_shouldDefaultToEnabled() {
    final TekuConfiguration config = getTekuConfigurationFromArguments();
    assertThat(config.beaconChain().attesterSlashingRejection())
        .isEqualTo(AttesterSlashingRejection.ENABLED);
  }

  @Test
  void rejectAttesterSlashings_shouldBeEnabledWhenSet() {
    final TekuConfiguration config =
        getTekuConfigurationFromArguments("--Xreject-attester-slashings-enabled");
    assertThat(config.beaconChain().attesterSlashingRejection())
        .isEqualTo(AttesterSlashingRejection.ENABLED);
  }

  @Test
  void rejectAttesterSlashings_shouldBeDisabledWhenSetToFalse() {
    final TekuConfiguration config =
        getTekuConfigurationFromArguments("--Xreject-attester-slashings-enabled=false");
    assertThat(config.beaconChain().attesterSlashingRejection())
        .isEqualTo(AttesterSlashingRejection.DISABLED);
  }
}
