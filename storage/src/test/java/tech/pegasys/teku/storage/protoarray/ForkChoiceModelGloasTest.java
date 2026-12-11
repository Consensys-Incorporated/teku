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

package tech.pegasys.teku.storage.protoarray;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ONE;
import static tech.pegasys.teku.infrastructure.unsigned.UInt64.ZERO;
import static tech.pegasys.teku.spec.executionlayer.ExecutionPayloadStatus.VALID;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.config.SpecConfigGloas;
import tech.pegasys.teku.spec.datastructures.blocks.BlockCheckpoints;
import tech.pegasys.teku.spec.datastructures.forkchoice.ForkChoiceNode;
import tech.pegasys.teku.spec.datastructures.state.Checkpoint;
import tech.pegasys.teku.spec.util.DataStructureUtil;

class ForkChoiceModelGloasTest {
  private final Spec spec = TestSpecFactory.createMinimalGloas();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final Checkpoint checkpoint = new Checkpoint(ZERO, Bytes32.ZERO);
  private final BlockCheckpoints checkpoints =
      new BlockCheckpoints(checkpoint, checkpoint, checkpoint, checkpoint);
  private final ProtoArray protoArray =
      ProtoArray.builder()
          .spec(spec)
          .currentEpoch(ZERO)
          .justifiedCheckpoint(checkpoint)
          .finalizedCheckpoint(checkpoint)
          .build();
  private final BlockNodeVariantsIndex variants = new BlockNodeVariantsIndex();
  private final ForkChoiceModelGloas model =
      new ForkChoiceModelGloas(SpecConfigGloas.required(spec.getGenesisSpecConfig()));

  @Test
  void processBlock_shouldPreserveFullVariantAndChildAncestryOnDuplicateImport() {
    final Bytes32 genesisRoot = dataStructureUtil.randomBytes32();
    final Bytes32 parentRoot = dataStructureUtil.randomBytes32();
    final Bytes32 childRoot = dataStructureUtil.randomBytes32();
    final Bytes32 payloadHash = dataStructureUtil.randomBytes32();
    final UInt64 gasLimit = UInt64.valueOf(30_000_000);
    processBlock(ZERO, genesisRoot, Bytes32.ZERO, Bytes32.ZERO);
    processBlock(ONE, parentRoot, genesisRoot, Bytes32.ZERO);
    model.onExecutionPayload(protoArray, variants, parentRoot, ONE, payloadHash, gasLimit, false);
    final int nodeCount = protoArray.getTotalTrackedNodeCount();

    processBlock(ONE, parentRoot, genesisRoot, Bytes32.ZERO);

    assertThat(protoArray.getTotalTrackedNodeCount()).isEqualTo(nodeCount);
    assertThat(variants.getFullNode(parentRoot)).contains(ForkChoiceNode.createFull(parentRoot));
    processBlock(UInt64.valueOf(2), childRoot, parentRoot, payloadHash);
    final ProtoNode child = protoArray.getNode(ForkChoiceNode.createBase(childRoot)).orElseThrow();
    assertThat(child.getParentIndex())
        .isEqualTo(protoArray.getNodeIndex(ForkChoiceNode.createFull(parentRoot)));
    assertThat(child.getExecutionBlockHash()).isEqualTo(payloadHash);
    assertThat(child.getExecutionBlockNumber()).isEqualTo(ONE);
    assertThat(child.getExecutionGasLimit()).isEqualTo(gasLimit);
  }

  @Test
  void getSupportedNode_shouldResolvePreGloasBlockToBaseNodeForAnyVote() {
    final Spec forkSpec = TestSpecFactory.createMinimalWithGloasForkEpoch(ONE);
    final ForkChoiceModelGloas forkModel =
        new ForkChoiceModelGloas(
            SpecConfigGloas.required(forkSpec.forMilestone(SpecMilestone.GLOAS).getConfig()));
    final UInt64 firstGloasSlot = forkSpec.computeStartSlotAtEpoch(ONE);
    final UInt64 preGloasSlot = firstGloasSlot.minus(1);
    final Bytes32 preGloasRoot = dataStructureUtil.randomBytes32();
    final Bytes32 gloasRoot = dataStructureUtil.randomBytes32();
    ForkChoiceModelPhase0.INSTANCE.processBlock(
        protoArray,
        variants,
        preGloasSlot,
        preGloasRoot,
        Bytes32.ZERO,
        Bytes32.ZERO,
        checkpoints,
        Optional.empty(),
        Optional.empty(),
        Optional.empty(),
        false);
    forkModel.processBlock(
        protoArray,
        variants,
        firstGloasSlot,
        gloasRoot,
        preGloasRoot,
        Bytes32.ZERO,
        checkpoints,
        Optional.empty(),
        Optional.of(Bytes32.ZERO),
        Optional.empty(),
        false);
    final Optional<ForkChoiceNode> preGloasBaseNode =
        Optional.of(ForkChoiceNode.createBase(preGloasRoot));

    // Pre-Gloas blocks have no FULL or EMPTY variant, so every vote supports the BASE node
    assertThat(forkModel.getSupportedNode(preGloasRoot, preGloasSlot, false, protoArray, variants))
        .isEqualTo(preGloasBaseNode);
    assertThat(
            forkModel.getSupportedNode(preGloasRoot, firstGloasSlot, false, protoArray, variants))
        .isEqualTo(preGloasBaseNode);
    assertThat(forkModel.getSupportedNode(preGloasRoot, firstGloasSlot, true, protoArray, variants))
        .isEqualTo(preGloasBaseNode);

    // Gloas blocks still resolve to their payload variant for votes from a later slot
    assertThat(
            forkModel.getSupportedNode(
                gloasRoot, firstGloasSlot.plus(1), false, protoArray, variants))
        .contains(ForkChoiceNode.createEmpty(gloasRoot));
    assertThat(
            forkModel.getSupportedNode(
                gloasRoot, firstGloasSlot.plus(1), true, protoArray, variants))
        .isEmpty();
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void validFullShouldValidateEmptyVariantsAlongItsAncestry(final boolean forkChoiceUpdated) {
    final Bytes32 genesis = dataStructureUtil.randomBytes32();
    final Bytes32 parent = dataStructureUtil.randomBytes32();
    final Bytes32 child = dataStructureUtil.randomBytes32();
    processBlock(ZERO, genesis, Bytes32.ZERO, Bytes32.ZERO);
    final Bytes32 genesisPayload = importPayload(genesis, true);
    processBlock(ONE, parent, genesis, genesisPayload);
    final Bytes32 parentPayload = importPayload(parent, true);
    processBlock(UInt64.valueOf(2), child, parent, parentPayload);
    importPayload(child, forkChoiceUpdated);

    final ProtoNode parentEmpty =
        protoArray.getNode(ForkChoiceNode.createEmpty(parent)).orElseThrow();
    final ProtoNode childEmpty =
        protoArray.getNode(ForkChoiceNode.createEmpty(child)).orElseThrow();
    assertThat(parentEmpty.isOptimistic()).isTrue();
    assertThat(childEmpty.isOptimistic()).isTrue();
    final HeadSelectionContext context =
        new HeadSelectionContext(model, variants, ZERO, Optional.empty());
    if (forkChoiceUpdated) {
      model.onForkChoiceUpdatedResult(
          protoArray,
          variants,
          ForkChoiceNode.createFull(child),
          VALID,
          Optional.empty(),
          false,
          context);
    } else {
      model.onExecutionPayloadResult(
          protoArray, variants, child, VALID, Optional.empty(), false, context);
    }

    assertThat(parentEmpty.isFullyValidated()).isTrue();
    assertThat(childEmpty.isFullyValidated()).isTrue();
  }

  private Bytes32 importPayload(final Bytes32 root, final boolean optimistic) {
    final Bytes32 payloadHash = dataStructureUtil.randomBytes32();
    model.onExecutionPayload(protoArray, variants, root, ONE, payloadHash, optimistic);
    return payloadHash;
  }

  private void processBlock(
      final UInt64 slot,
      final Bytes32 root,
      final Bytes32 parentRoot,
      final Bytes32 parentPayloadHash) {
    model.processBlock(
        protoArray,
        variants,
        slot,
        root,
        parentRoot,
        Bytes32.ZERO,
        checkpoints,
        Optional.empty(),
        Optional.of(parentPayloadHash),
        Optional.empty(),
        false);
  }
}
