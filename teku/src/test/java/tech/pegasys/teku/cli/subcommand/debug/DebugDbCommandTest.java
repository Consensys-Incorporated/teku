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

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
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

class DebugDbCommandTest {

  private static final Bytes32 ANCHOR = root(0xa0);

  @Test
  void printsASoundDatabase() {
    final StateDiffVerificationReport report =
        report(
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            Optional.of(List.of()),
            List.of(),
            List.of(),
            false);
    assertThat(report.hasProblems()).isFalse();

    assertThat(print(report))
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
    final StateDiffVerificationReport report =
        report(
            List.of(new RefCountMismatch(root(0x51), 0, Optional.of(UInt64.ONE))),
            List.of(),
            List.of(),
            List.of(),
            Optional.of(List.of()),
            List.of(
                new NodeValueProblem(root(1), NodeValueProblem.Kind.NO_PAYLOAD),
                new NodeValueProblem(root(2), NodeValueProblem.Kind.NO_REFS),
                new NodeValueProblem(root(3), NodeValueProblem.Kind.PAYLOAD_WITHOUT_METADATA),
                new NodeValueProblem(root(4), NodeValueProblem.Kind.REFS_WITHOUT_METADATA),
                new NodeValueProblem(root(5), NodeValueProblem.Kind.REFS_CHECKSUM_MISMATCH),
                new NodeValueProblem(root(6), NodeValueProblem.Kind.REFS_DIFFER_FROM_PAYLOAD)),
            List.of(
                new IndexProblem(UInt64.valueOf(64), root(7), IndexProblem.Kind.NO_NODE),
                new IndexProblem(UInt64.valueOf(96), root(8), IndexProblem.Kind.SLOT_MISMATCH)),
            true);
    assertThat(report.hasProblems()).isTrue();

    assertThat(print(report))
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
    final StateDiffVerificationReport report =
        report(
            List.of(new RefCountMismatch(root(0x51), 0, Optional.of(UInt64.ONE))),
            List.of(),
            List.of(),
            List.of(new CorruptNode(root(1), "undecodable metadata")),
            Optional.of(List.of()),
            List.of(),
            List.of(),
            false);

    assertThat(print(report))
        .contains(
            """
            Reference count mismatches:  1
              Note: references held by undecodable nodes, nodes without payload and values left \
            without metadata are not recounted.
              This may explain stored counts above the recount and unreferenced supernodes.
            """);
  }

  @Test
  void printsNoNoteUnderCountMismatchesAlone() {
    final StateDiffVerificationReport report =
        report(
            List.of(new RefCountMismatch(root(0x51), 2, Optional.of(UInt64.ONE))),
            List.of(),
            List.of(),
            List.of(),
            Optional.of(List.of()),
            List.of(),
            List.of(),
            false);

    assertThat(print(report)).doesNotContain("Note:");
  }

  @Test
  void printsNoNoteWithoutCountMismatches() {
    final StateDiffVerificationReport report =
        report(
            List.of(),
            List.of(),
            List.of(),
            List.of(new CorruptNode(root(1), "undecodable metadata")),
            Optional.of(List.of()),
            List.of(new NodeValueProblem(root(1), NodeValueProblem.Kind.NO_PAYLOAD)),
            List.of(),
            false);

    assertThat(print(report)).doesNotContain("Note:");
  }

  @Test
  void printsAFailedAnchorReconstruction() {
    final StateDiffVerificationReport report =
        report(
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            Optional.of(List.of()),
            List.of(),
            List.of(),
            false,
            Optional.of("Missing parent node " + root(0x20)));
    assertThat(report.hasProblems()).isTrue();

    assertThat(print(report))
        .contains(
            "Anchor reconstruction:       FAILED after 7 ms: Missing parent node %s\n"
                .formatted(root(0x20)))
        .endsWith("Problems found.\n");
  }

  @Test
  void findsNoProblemsWhenOnlyUnretainedNodesAreReported() {
    final StateDiffVerificationReport report =
        report(
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            Optional.of(List.of(root(0x50), root(0x51))),
            List.of(),
            List.of(),
            false);
    assertThat(report.hasProblems()).isFalse();

    assertThat(print(report))
        .contains("Unretained nodes (warning):  2\n  %s\n  %s\n".formatted(root(0x50), root(0x51)))
        .endsWith("No problems found.\n");
  }

  @Test
  void capsLongListsAtTenEntries() {
    final List<RefCountMismatch> mismatches =
        IntStream.range(0, 12)
            .mapToObj(i -> new RefCountMismatch(root(0x10 + i), 0, Optional.of(UInt64.ONE)))
            .toList();
    final List<Bytes32> unreferenced =
        IntStream.range(0, 11).mapToObj(i -> root(0x30 + i)).toList();
    final List<Bytes32> unretained = IntStream.range(0, 13).mapToObj(i -> root(0x50 + i)).toList();
    final StateDiffVerificationReport report =
        report(
            mismatches,
            unreferenced,
            List.of(),
            List.of(),
            Optional.of(unretained),
            List.of(),
            List.of(),
            false);

    final String output = print(report);

    assertThat(output)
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
    final StateDiffVerificationReport report =
        report(
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            Optional.empty(),
            List.of(),
            List.of(),
            false);

    assertThat(print(report)).contains("Unretained nodes (warning):  not checked\n");
  }

  private static StateDiffVerificationReport report(
      final List<RefCountMismatch> refCountMismatches,
      final List<Bytes32> unreferencedSupernodes,
      final List<Bytes32> nodesWithMissingParent,
      final List<CorruptNode> corruptNodes,
      final Optional<List<Bytes32>> unretainedNodes,
      final List<NodeValueProblem> nodeValueProblems,
      final List<IndexProblem> indexProblems,
      final boolean draining) {
    return report(
        refCountMismatches,
        unreferencedSupernodes,
        nodesWithMissingParent,
        corruptNodes,
        unretainedNodes,
        nodeValueProblems,
        indexProblems,
        draining,
        Optional.empty());
  }

  private static StateDiffVerificationReport report(
      final List<RefCountMismatch> refCountMismatches,
      final List<Bytes32> unreferencedSupernodes,
      final List<Bytes32> nodesWithMissingParent,
      final List<CorruptNode> corruptNodes,
      final Optional<List<Bytes32>> unretainedNodes,
      final List<NodeValueProblem> nodeValueProblems,
      final List<IndexProblem> indexProblems,
      final boolean draining,
      final Optional<String> anchorReconstructionError) {
    return new StateDiffVerificationReport(
        5,
        3,
        refCountMismatches,
        List.of(),
        unreferencedSupernodes,
        3,
        List.of(),
        nodesWithMissingParent,
        corruptNodes,
        Optional.of(ANCHOR),
        2,
        7,
        anchorReconstructionError,
        unretainedNodes,
        nodeValueProblems,
        indexProblems,
        draining);
  }

  private static String print(final StateDiffVerificationReport report) {
    final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (final PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
      DebugDbCommand.printStateDiffVerificationReport(report, out);
    }
    return bytes.toString(StandardCharsets.UTF_8).replace(System.lineSeparator(), "\n");
  }

  private static Bytes32 root(final int value) {
    return Bytes32.leftPad(Bytes.of(value));
  }
}
