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

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.ethtests.finder.MerkleProofTestFinder.PROOF_DATA_FILE;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSSignature;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.infrastructure.ssz.collections.SszBytes32Vector;
import tech.pegasys.teku.infrastructure.ssz.primitive.SszBytes32;
import tech.pegasys.teku.infrastructure.ssz.schema.collections.SszBytes32VectorSchema;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.reference.TestDataUtils;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.datastructures.blocks.SignedBeaconBlock;
import tech.pegasys.teku.spec.datastructures.blocks.blockbody.BeaconBlockBody;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientBootstrapSchema;
import tech.pegasys.teku.spec.datastructures.lightclient.LightClientHeader;
import tech.pegasys.teku.spec.datastructures.lightclient.versions.capella.LightClientHeaderCapella;
import tech.pegasys.teku.spec.datastructures.lightclient.versions.gloas.LightClientHeaderGloas;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.altair.BeaconStateAltair;
import tech.pegasys.teku.spec.logic.common.helpers.Predicates;
import tech.pegasys.teku.spec.schemas.SchemaDefinitions;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsAltair;

/** Checks the merkle proofs that Teku generates for the light client data it serves. */
public class LightClientSingleMerkleProofTestExecutor implements TestExecutor {

  private static final String OBJECT_SSZ_FILE = "object.ssz_snappy";

  @Override
  public void runTest(final TestDefinition testDefinition) throws Throwable {
    final Data data = TestDataUtils.loadYaml(testDefinition, PROOF_DATA_FILE, Data.class);
    final Spec spec = testDefinition.getSpec();

    switch (testDefinition.getTestName()) {
      case "BeaconState/current_sync_committee_merkle_proof" -> {
        final BeaconStateAltair state = loadState(testDefinition);
        assertProof(
            spec,
            data,
            state.hashTreeRoot(),
            state.getCurrentSyncCommittee().hashTreeRoot(),
            state.createCurrentSyncCommitteeProof());
      }
      case "BeaconState/next_sync_committee_merkle_proof" -> {
        final BeaconStateAltair state = loadState(testDefinition);
        assertProof(
            spec,
            data,
            state.hashTreeRoot(),
            state.getNextSyncCommittee().hashTreeRoot(),
            state.createNextSyncCommitteeProof());
      }
      case "BeaconState/finality_root_merkle_proof" -> {
        final BeaconStateAltair state = loadState(testDefinition);
        assertProof(
            spec,
            data,
            state.hashTreeRoot(),
            state.getFinalizedCheckpoint().getRoot(),
            state.createFinalityBranchProof());
      }
      case "BeaconBlockBody/execution_merkle_proof" -> {
        final BeaconBlockBody body = loadBlockBody(testDefinition);
        final LightClientHeaderCapella header =
            createHeader(spec, body).toVersionCapella().orElseThrow();
        assertProof(
            spec,
            data,
            body.hashTreeRoot(),
            header.getExecution().hashTreeRoot(),
            header.getExecutionBranch());
      }
      case "BeaconBlockBody/execution_block_hash_merkle_proof" -> {
        final BeaconBlockBody body = loadBlockBody(testDefinition);
        final LightClientHeaderGloas header =
            createHeader(spec, body).toVersionGloas().orElseThrow();
        assertProof(
            spec,
            data,
            body.hashTreeRoot(),
            header.getExecutionBlockHash().get(),
            header.getExecutionBranch());
      }
      default ->
          throw new UnsupportedOperationException(
              "Unsupported light client merkle proof test " + testDefinition.getTestName());
    }
  }

  private static BeaconStateAltair loadState(final TestDefinition testDefinition) {
    return BeaconStateAltair.required(
        TestDataUtils.loadStateFromSsz(testDefinition, OBJECT_SSZ_FILE));
  }

  private static BeaconBlockBody loadBlockBody(final TestDefinition testDefinition) {
    return TestDataUtils.loadSsz(
        testDefinition,
        OBJECT_SSZ_FILE,
        testDefinition.getSpec().getGenesisSchemaDefinitions().getBeaconBlockBodySchema());
  }

  /** Wraps the body in a block, as that is what light client headers are created from. */
  private static LightClientHeader createHeader(final Spec spec, final BeaconBlockBody body) {
    final SchemaDefinitions schemaDefinitions = spec.getGenesisSchemaDefinitions();
    final SignedBeaconBlock block =
        schemaDefinitions
            .getSignedBeaconBlockSchema()
            .create(
                schemaDefinitions
                    .getBeaconBlockSchema()
                    .create(UInt64.ZERO, UInt64.ZERO, Bytes32.ZERO, Bytes32.ZERO, body),
                BLSSignature.empty());
    final LightClientBootstrapSchema bootstrapSchema =
        SchemaDefinitionsAltair.required(schemaDefinitions).getLightClientBootstrapSchema();
    return spec.getLightClientUtilRequired(block.getSlot())
        .createLightClientBootstrap(
            block,
            bootstrapSchema.getDefault().getCurrentSyncCommittee(),
            bootstrapSchema.getDefault().getSyncCommitteeBranch())
        .getLightClientHeader();
  }

  private static void assertProof(
      final Spec spec,
      final Data data,
      final Bytes32 objectRoot,
      final Bytes32 leaf,
      final SszBytes32Vector proof) {
    final List<Bytes32> expectedBranch = data.branch.stream().map(Bytes32::fromHexString).toList();
    final SszBytes32Vector expectedProof =
        SszBytes32VectorSchema.create(expectedBranch.size())
            .createFromElements(expectedBranch.stream().map(SszBytes32::of).toList());

    assertThat(leaf).isEqualTo(Bytes32.fromHexString(data.leaf));
    assertThat(proof.asListUnboxed()).isEqualTo(expectedBranch);
    assertThat(
            new Predicates(spec.getGenesisSpecConfig())
                .isValidMerkleBranch(
                    leaf, expectedProof, expectedBranch.size(), data.leafIndex, objectRoot))
        .isTrue();
  }

  private static class Data {
    @JsonProperty(value = "leaf", required = true)
    private String leaf;

    @JsonProperty(value = "leaf_index", required = true)
    private int leafIndex;

    @JsonProperty(value = "branch", required = true)
    private List<String> branch;
  }
}
