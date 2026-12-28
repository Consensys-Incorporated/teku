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

package tech.pegasys.teku.cli.subcommand.debug;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.CorruptNode;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.IndexProblem;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.NodeValueProblem;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.RefCountMismatch;

class StateDiffReportPrinterTest {

  private static final Bytes32 ANCHOR = root(0xa0);
  private final List<RefCountMismatch> mismatches = new ArrayList<>();
  private final List<Bytes32> unreferenced = new ArrayList<>();
  private final List<CorruptNode> corruptNodes = new ArrayList<>();
  private final List<NodeValueProblem> nodeValueProblems = new ArrayList<>();
  private final List<IndexProblem> indexProblems = new ArrayList<>();
  private Optional<List<Bytes32>> unretainedNodes = Optional.of(List.of());
  private Optional<String> anchorError = Optional.empty();
  private boolean draining;

  @Test
  void printsASoundDatabase() {
    assertThat(printReport())
        .isEqualTo(
            """
            Nodes:                       5
            Supernodes:                  3
            Reference count mismatches:  0
            Missing supernodes:          0
            Unreferenced supernodes:     0
            Supernodes hash-checked:     3
            Supernode hash mismatches:   0
            Nodes with missing parent:   0
            Corrupt nodes:               0
            Nodes without payload:       0
            Nodes without ref list:      0
            Payloads without metadata:   0
            Ref lists without metadata:  0
            Ref lists failing checksum:  0
            Ref lists unlike payload:    0
            Index entries without node:  0
            Index entries at wrong slot: 0
            Finalized anchor:            %s
            Anchor chain length:         2
            Anchor reconstruction:       OK in 7 ms
            Unretained nodes (warning):  0
            Draining marker:             absent
            No problems found.
            """
                .formatted(ANCHOR));
  }

  @Test
  void printsEachNodeValueAndIndexProblemAndTheDrainingMarker() {
    mismatches.add(new RefCountMismatch(root(0x51), 0, Optional.of(UInt64.ONE)));
    nodeValueProblems.add(new NodeValueProblem(root(1), NodeValueProblem.Kind.NO_PAYLOAD));
    nodeValueProblems.add(new NodeValueProblem(root(2), NodeValueProblem.Kind.NO_REFS));
    nodeValueProblems.add(
        new NodeValueProblem(root(3), NodeValueProblem.Kind.PAYLOAD_WITHOUT_METADATA));
    nodeValueProblems.add(
        new NodeValueProblem(root(4), NodeValueProblem.Kind.REFS_WITHOUT_METADATA));
    nodeValueProblems.add(
        new NodeValueProblem(root(5), NodeValueProblem.Kind.REFS_CHECKSUM_MISMATCH));
    nodeValueProblems.add(
        new NodeValueProblem(root(6), NodeValueProblem.Kind.REFS_DIFFER_FROM_PAYLOAD));
    indexProblems.add(new IndexProblem(UInt64.valueOf(64), root(7), IndexProblem.Kind.NO_NODE));
    indexProblems.add(
        new IndexProblem(UInt64.valueOf(96), root(8), IndexProblem.Kind.SLOT_MISMATCH));
    draining = true;

    assertThat(printReport())
        .isEqualTo(
            """
            Nodes:                       5
            Supernodes:                  3
            Reference count mismatches:  1
              Note: references held by undecodable nodes, nodes without payload and values left \
            without metadata are not recounted.
              This may explain stored counts above the recount and unreferenced supernodes.
              %s: referenced by 0 nodes, stored count 1
            Missing supernodes:          0
            Unreferenced supernodes:     0
            Supernodes hash-checked:     3
            Supernode hash mismatches:   0
            Nodes with missing parent:   0
            Corrupt nodes:               0
            Nodes without payload:       1
              %s
            Nodes without ref list:      1
              %s
            Payloads without metadata:   1
              %s
            Ref lists without metadata:  1
              %s
            Ref lists failing checksum:  1
              %s
            Ref lists unlike payload:    1
              %s
            Index entries without node:  1
              slot 64: %s
            Index entries at wrong slot: 1
              slot 96: %s
            Finalized anchor:            %s
            Anchor chain length:         2
            Anchor reconstruction:       OK in 7 ms
            Unretained nodes (warning):  0
            Draining marker:             present
              prune-state-diffs did not complete: run `teku debug-tools db prune-state-diffs \
            --data-path=<data path> --network=<network>` until it completes
            Problems found.
            """
                .formatted(
                    root(0x51),
                    root(1),
                    root(2),
                    root(3),
                    root(4),
                    root(5),
                    root(6),
                    root(7),
                    root(8),
                    ANCHOR));
  }

  @Test
  void printsTheNoteUnderCountMismatchesWhenANodeIsCorrupt() {
    mismatches.add(new RefCountMismatch(root(0x51), 0, Optional.of(UInt64.ONE)));
    corruptNodes.add(new CorruptNode(root(1), "undecodable metadata"));

    assertThat(printReport())
        .contains("Reference count mismatches:  1\n  Note:", root(1) + ": undecodable metadata");
  }

  @Test
  void printsNoNoteUnderCountMismatchesAlone() {
    mismatches.add(new RefCountMismatch(root(0x51), 2, Optional.empty()));

    assertThat(printReport())
        .contains("referenced by 2 nodes, stored count none")
        .doesNotContain("Note:");
  }

  @Test
  void printsNoNoteWithoutCountMismatches() {
    corruptNodes.add(new CorruptNode(root(1), "undecodable metadata"));
    nodeValueProblems.add(new NodeValueProblem(root(1), NodeValueProblem.Kind.NO_PAYLOAD));

    assertThat(printReport()).doesNotContain("Note:");
  }

  @Test
  void printsAFailedAnchorReconstruction() {
    anchorError = Optional.of("Missing parent node " + root(0x20));

    assertThat(printReport())
        .contains(
            "Anchor reconstruction:       FAILED after 7 ms: Missing parent node %s\n"
                .formatted(root(0x20)))
        .endsWith("Problems found.\n");
  }

  @Test
  void findsNoProblemsWhenOnlyUnretainedNodesAreReported() {
    unretainedNodes = Optional.of(List.of(root(0x50), root(0x51)));

    assertThat(printReport())
        .contains("Unretained nodes (warning):  2\n  %s\n  %s\n".formatted(root(0x50), root(0x51)))
        .endsWith("No problems found.\n");
  }

  @Test
  void capsLongListsAtTenEntries() {
    IntStream.range(0, 12)
        .forEach(
            i -> mismatches.add(new RefCountMismatch(root(0x10 + i), 0, Optional.of(UInt64.ONE))));
    IntStream.range(0, 11).forEach(i -> unreferenced.add(root(0x30 + i)));
    unretainedNodes = Optional.of(IntStream.range(0, 13).mapToObj(i -> root(0x50 + i)).toList());

    assertThat(printReport())
        .contains(
            "Reference count mismatches:  12\n",
            "  %s: referenced by 0 nodes, stored count 1\n  ... and 2 more\nMissing supernodes:"
                .formatted(root(0x19)),
            "Unreferenced supernodes:     11\n",
            "  %s\n  ... and 1 more\nSupernodes hash-checked:".formatted(root(0x39)),
            "Unretained nodes (warning):  13\n",
            "  %s\n  ... and 3 more\nDraining marker:".formatted(root(0x59)))
        .doesNotContain(
            root(0x1a).toHexString(), root(0x3a).toHexString(), root(0x5a).toHexString());
  }

  @Test
  void printsUnretainedNodesNotCheckedWithoutARetainedSet() {
    unretainedNodes = Optional.empty();

    assertThat(printReport()).contains("Unretained nodes (warning):  not checked\n");
  }

  private String printReport() {
    final StateDiffVerificationReport report =
        new StateDiffVerificationReport(
            5,
            3,
            mismatches,
            List.of(),
            unreferenced,
            3,
            List.of(),
            List.of(),
            corruptNodes,
            Optional.of(ANCHOR),
            2,
            7,
            anchorError,
            unretainedNodes,
            nodeValueProblems,
            indexProblems,
            draining);
    final StringWriter output = new StringWriter();
    new StateDiffReportPrinter(new PrintWriter(output)).print(report);
    return output.toString().replace(System.lineSeparator(), "\n");
  }

  private static Bytes32 root(final int value) {
    return Bytes32.leftPad(Bytes.of(value));
  }
}
