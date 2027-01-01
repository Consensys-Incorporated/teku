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

package tech.pegasys.teku.reference.altair.light_client;

import com.google.common.collect.ImmutableMap;
import tech.pegasys.teku.reference.TestExecutor;

public class LightClientTests {

  public static final ImmutableMap<String, TestExecutor> LIGHT_CLIENT_TEST_TYPES =
      ImmutableMap.<String, TestExecutor>builder()
          .put("light_client/single_merkle_proof", new LightClientSingleMerkleProofTestExecutor())
          .put("light_client/update_ranking", new LightClientUpdateRankingTestExecutor())
          .put(
              "light_client/data_collection",
              new LightClientDataCollectionTestExecutor(
                  // TODO: LightClientServerService removes the updates of orphaned blocks, but
                  // doesn't restore those of the blocks that become canonical again in a reorg
                  "light_client_data_collection",
                  // TODO: as above, and it also leaves out the finality branch when nothing is
                  // finalized yet and the attested state is past SLOTS_PER_HISTORICAL_ROOT
                  "capella_deneb_reorg_aligned",
                  "capella_deneb_reorg_unaligned",
                  "deneb_electra_reorg_aligned",
                  "deneb_electra_reorg_unaligned"))
          // Teku serves light clients, but doesn't implement the light client side of the protocol
          .put("light_client/sync", TestExecutor.IGNORE_TESTS)
          .build();
}
