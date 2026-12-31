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

package tech.pegasys.teku.spec.constants;

import static tech.pegasys.teku.spec.config.SpecConfigGloas.BUILDER_INDEX_FLAG;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;

public class PqConstants {
  // XMSS
  public static final int XMSS_SIGNATURE_SIZE = 2264;
  public static final int XMSS_PUBKEY_SIZE = 40;

  // Incentivization weights: the sync committee's weight moves to the source and head flags. With
  // IncentivizationWeights' TIMELY_TARGET_WEIGHT and PROPOSER_WEIGHT they still sum to
  // WEIGHT_DENOMINATOR.
  public static final UInt64 TIMELY_SOURCE_WEIGHT_IZAR = UInt64.valueOf(15);
  public static final UInt64 TIMELY_HEAD_WEIGHT_IZAR = UInt64.valueOf(15);

  // Participation flag weights
  public static final List<UInt64> PARTICIPATION_FLAG_WEIGHTS_IZAR =
      List.of(
          TIMELY_SOURCE_WEIGHT_IZAR,
          IncentivizationWeights.TIMELY_TARGET_WEIGHT,
          TIMELY_HEAD_WEIGHT_IZAR);

  // VRF
  public static final int VRF_TREE_DEPTH = 32;
  public static final int VRF_NODE_SIZE = 40;

  /** {@code VRFRoot()}: the root of a validator that has no VRF key and so never proposes. */
  public static final Bytes ZERO_VRF_ROOT = Bytes.wrap(new byte[VRF_NODE_SIZE]);

  public static final Bytes VRF_LEAF_DOMAIN =
      Bytes.wrap("VRF_LEAF".getBytes(StandardCharsets.US_ASCII));

  // Deposits: a deposit's key field is this prefix and the XMSS key
  public static final Bytes XMSS_DEPOSIT_PREFIX = Bytes.wrap(new byte[8]);

  /**
   * The builder of the withdrawals that refund deposits of the contracts from before Izar. It has
   * no registry entry and no balance.
   */
  public static final UInt64 BUILDER_INDEX_DEPOSIT_REFUND = BUILDER_INDEX_FLAG.minus(1);

  // Validator versions: a validator that registered no XMSS key keeps the version of its
  // withdrawal credentials from before Izar
  public static final int BLS_VALIDATOR_VERSION = 0;
  public static final int ETH1_VALIDATOR_VERSION = 1;
  public static final int COMPOUNDING_VALIDATOR_VERSION = 2;
  public static final int PQ_VALIDATOR_VERSION = 3;

  // Validator guide
  public static final Bytes VRF_SECRET_DOMAIN =
      Bytes.wrap("VRF_SECRET".getBytes(StandardCharsets.US_ASCII));
  public static final int VRF_SECRET_BATCH_SIZE = 1024;
  public static final UInt64 XMSS_KEY_LEAVES = UInt64.valueOf(1L << 32);

  private PqConstants() {}
}
