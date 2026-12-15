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

package tech.pegasys.teku.spec.config;

import java.util.Optional;
import tech.pegasys.teku.spec.SpecMilestone;

/** Heze adds no configuration: FOCIL (EIP-7805), which it held, is declined for Hegotá. */
public class SpecConfigHezeImpl extends DelegatingSpecConfigGloas implements SpecConfigHeze {

  public SpecConfigHezeImpl(final SpecConfigGloas specConfig) {
    super(specConfig);
  }

  @Override
  public SpecMilestone getMilestone() {
    return SpecMilestone.HEZE;
  }

  @Override
  public Optional<SpecConfigHeze> toVersionHeze() {
    return Optional.of(this);
  }
}
