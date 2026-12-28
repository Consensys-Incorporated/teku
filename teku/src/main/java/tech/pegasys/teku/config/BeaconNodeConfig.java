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

package tech.pegasys.teku.config;

public record BeaconNodeConfig(
    boolean eventChannelVirtualThreadsEnabled, boolean rejectAttesterSlashingsEnabled) {

  public static final boolean DEFAULT_EVENT_CHANNEL_VIRTUAL_THREADS_ENABLED = true;
  public static final boolean DEFAULT_REJECT_ATTESTER_SLASHINGS_ENABLED = true;

  public static Builder builder() {
    return new Builder();
  }

  public static class Builder {

    private boolean eventChannelVirtualThreadsEnabled =
        DEFAULT_EVENT_CHANNEL_VIRTUAL_THREADS_ENABLED;
    private boolean rejectAttesterSlashingsEnabled = DEFAULT_REJECT_ATTESTER_SLASHINGS_ENABLED;

    public Builder eventChannelVirtualThreadsEnabled(
        final boolean eventChannelVirtualThreadsEnabled) {
      this.eventChannelVirtualThreadsEnabled = eventChannelVirtualThreadsEnabled;
      return this;
    }

    public Builder rejectAttesterSlashingsEnabled(final boolean rejectAttesterSlashingsEnabled) {
      this.rejectAttesterSlashingsEnabled = rejectAttesterSlashingsEnabled;
      return this;
    }

    public BeaconNodeConfig build() {
      return new BeaconNodeConfig(
          eventChannelVirtualThreadsEnabled, rejectAttesterSlashingsEnabled);
    }
  }
}
