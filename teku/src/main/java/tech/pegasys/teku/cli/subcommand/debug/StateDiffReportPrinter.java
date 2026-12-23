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

import static java.util.stream.Collectors.groupingBy;

import java.io.PrintWriter;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.IndexProblem;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.NodeValueProblem;

/** Prints a {@link StateDiffVerificationReport}, one count per check with its first entries. */
class StateDiffReportPrinter {
  private static final int MAX_LISTED_ENTRIES = 10;
  private final PrintWriter out;

  StateDiffReportPrinter(final PrintWriter out) {
    this.out = out;
  }

  void print(final StateDiffVerificationReport report) {
    printRow("Nodes", report.nodeCount());
    printRow("Supernodes", report.supernodeCount());
    printRefCountMismatches(report);
    printRoots("Missing supernodes", report.missingSupernodes());
    printRoots("Unreferenced supernodes", report.unreferencedSupernodes());
    printRow("Supernodes hash-checked", report.supernodesHashChecked());
    printRoots("Supernode hash mismatches", report.supernodeHashMismatches());
    printRoots("Nodes with missing parent", report.nodesWithMissingParent());
    printList("Corrupt nodes", report.corruptNodes(), node -> node.root() + ": " + node.reason());
    printNodeValueProblems(report.nodeValueProblems());
    printIndexProblems(report.indexProblems());

    printRow("Finalized anchor", report.anchorRoot().map(Bytes32::toHexString).orElse("none"));
    printRow("Anchor chain length", report.anchorChainLength());
    final long millis = report.anchorReconstructionMillis();
    printRow(
        "Anchor reconstruction",
        report
            .anchorReconstructionError()
            .map(error -> "FAILED after " + millis + " ms: " + error)
            .orElse("OK in " + millis + " ms"));
    report
        .unretainedNodes()
        .ifPresentOrElse(
            nodes -> printRoots("Unretained nodes (warning)", nodes),
            () -> printRow("Unretained nodes (warning)", "not checked"));
    printRow("Draining marker", report.draining() ? "present" : "absent");
    if (report.draining()) {
      out.println(
          "  prune-state-diffs did not complete: run `teku debug-tools db prune-state-diffs"
              + " --data-path=<data path> --network=<network>` until it completes");
    }
    out.println(report.hasProblems() ? "Problems found." : "No problems found.");
  }

  private void printRefCountMismatches(final StateDiffVerificationReport report) {
    printRow("Reference count mismatches", report.refCountMismatches().size());
    if (!report.refCountMismatches().isEmpty()
        && (!report.corruptNodes().isEmpty() || !report.nodeValueProblems().isEmpty())) {
      out.println(
          "  Note: references held by undecodable nodes, nodes without payload and values left"
              + " without metadata are not recounted.");
      out.println(
          "  This may explain stored counts above the recount and unreferenced supernodes.");
    }
    printEntries(
        report.refCountMismatches(),
        mismatch ->
            "%s: referenced by %d nodes, stored count %s"
                .formatted(
                    mismatch.hash(),
                    mismatch.referencingNodes(),
                    mismatch.storedCount().map(UInt64::toString).orElse("none")));
  }

  private void printNodeValueProblems(final List<NodeValueProblem> problems) {
    final Map<NodeValueProblem.Kind, List<NodeValueProblem>> byKind =
        problems.stream().collect(groupingBy(NodeValueProblem::kind));
    for (final NodeValueProblem.Kind kind : NodeValueProblem.Kind.values()) {
      final String label =
          switch (kind) {
            case NO_PAYLOAD -> "Nodes without payload";
            case NO_REFS -> "Nodes without ref list";
            case PAYLOAD_WITHOUT_METADATA -> "Payloads without metadata";
            case REFS_WITHOUT_METADATA -> "Ref lists without metadata";
            case REFS_CHECKSUM_MISMATCH -> "Ref lists failing checksum";
            case REFS_DIFFER_FROM_PAYLOAD -> "Ref lists unlike payload";
          };
      printList(
          label, byKind.getOrDefault(kind, List.of()), problem -> problem.root().toHexString());
    }
  }

  private void printIndexProblems(final List<IndexProblem> problems) {
    final Map<IndexProblem.Kind, List<IndexProblem>> byKind =
        problems.stream().collect(groupingBy(IndexProblem::kind));
    for (final IndexProblem.Kind kind : IndexProblem.Kind.values()) {
      final String label =
          switch (kind) {
            case NO_NODE -> "Index entries without node";
            case SLOT_MISMATCH -> "Index entries at wrong slot";
          };
      printList(
          label,
          byKind.getOrDefault(kind, List.of()),
          problem -> "slot " + problem.slot() + ": " + problem.root());
    }
  }

  private void printRow(final String label, final Object value) {
    out.printf("%-29s%s%n", label + ":", value);
  }

  private void printRoots(final String label, final List<Bytes32> roots) {
    printList(label, roots, Bytes32::toHexString);
  }

  private <T> void printList(
      final String label, final List<T> entries, final Function<T, String> format) {
    printRow(label, entries.size());
    printEntries(entries, format);
  }

  private <T> void printEntries(final List<T> entries, final Function<T, String> format) {
    entries.stream()
        .limit(MAX_LISTED_ENTRIES)
        .forEach(entry -> out.println("  " + format.apply(entry)));
    if (entries.size() > MAX_LISTED_ENTRIES) {
      out.printf("  ... and %d more%n", entries.size() - MAX_LISTED_ENTRIES);
    }
  }
}
