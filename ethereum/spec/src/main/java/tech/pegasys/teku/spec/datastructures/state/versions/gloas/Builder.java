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

package tech.pegasys.teku.spec.datastructures.state.versions.gloas;

import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.ssz.SszContainer;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.BuilderPq;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * A builder in the registry. {@link BuilderGloas} is the BLS-keyed builder of Gloas and Heze; PQ's
 * builder, {@link BuilderPq}, is keyed by a leanXMSS public key and has no BLS key.
 */
public interface Builder extends SszContainer {

  /**
   * @throws UnsupportedOperationException for a PQ builder, which has no BLS key
   */
  BLSPublicKey getPublicKey();

  /**
   * @throws UnsupportedOperationException for a BLS-keyed builder, which has no XMSS key
   */
  default XmssPublicKey getXmssPublicKey() {
    throw new UnsupportedOperationException("A BLS-keyed builder has no XMSS public key");
  }

  int getVersion();

  Eth1Address getExecutionAddress();

  UInt64 getBalance();

  UInt64 getDepositEpoch();

  UInt64 getWithdrawableEpoch();

  Builder copyWithNewWithdrawableEpoch(UInt64 withdrawableEpoch);

  Builder copyWithNewBalance(UInt64 balance);
}
