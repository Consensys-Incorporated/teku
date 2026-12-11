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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.storage.server.Database;
import tech.pegasys.teku.storage.server.DatabaseStorageException;
import tech.pegasys.teku.storage.server.DatabaseVersion;
import tech.pegasys.teku.storage.server.StateDiffPruneReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.CorruptNode;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.IndexProblem;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.NodeValueProblem;
import tech.pegasys.teku.storage.server.StateDiffVerificationReport.RefCountMismatch;
import tech.pegasys.teku.storage.server.StateStorageMode;
import tech.pegasys.teku.storage.server.kvstore.StateDiffStorageFaults;
import tech.pegasys.teku.storage.storageSystem.InMemoryStorageSystemBuilder;
import tech.pegasys.teku.storage.storageSystem.StorageSystem;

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
              Note: 3 roots listed below as corrupt, without payload, or a payload or ref list \
            without metadata hold references that are not recounted:
              each count they hold appears here with the stored count above the recount, and a \
            supernode only they held as unreferenced.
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
  void countsEachRootHoldingUnrecountedReferencesOnce() {
    final StateDiffVerificationReport report =
        report(
            List.of(new RefCountMismatch(root(0x51), 0, Optional.of(UInt64.ONE))),
            List.of(),
            List.of(),
            List.of(new CorruptNode(root(1), "undecodable metadata")),
            Optional.of(List.of()),
            List.of(
                new NodeValueProblem(root(1), NodeValueProblem.Kind.NO_PAYLOAD),
                new NodeValueProblem(root(2), NodeValueProblem.Kind.PAYLOAD_WITHOUT_METADATA),
                new NodeValueProblem(root(2), NodeValueProblem.Kind.REFS_WITHOUT_METADATA)),
            List.of(),
            false);

    assertThat(print(report))
        .contains(
            "  Note: 2 roots listed below as corrupt, without payload, or a payload or ref list"
                + " without metadata hold references that are not recounted:\n");
  }

  @Test
  void printsNoNoteUnderCountMismatchesWithoutRootsHoldingUnrecountedReferences() {
    final StateDiffVerificationReport report =
        report(
            List.of(new RefCountMismatch(root(0x51), 2, Optional.of(UInt64.ONE))),
            List.of(),
            List.of(),
            List.of(),
            Optional.of(List.of()),
            List.of(new NodeValueProblem(root(5), NodeValueProblem.Kind.REFS_CHECKSUM_MISMATCH)),
            List.of(),
            false);

    assertThat(print(report)).doesNotContain("Note:");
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

  @Test
  void printsThePruneTotals() {
    final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (final PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
      DebugDbCommand.printStateDiffPruneReport(new StateDiffPruneReport(41, 30, 37), out);
    }

    assertThat(text(bytes))
        .isEqualTo(
            """
            Nodes read:                  41
            Nodes deleted:               30
            Index entries deleted:       37
            """);
  }

  @Test
  void pruneStateDiffsPrintsProgressTotalsAndTheVerification() {
    final Database database = mock(Database.class);
    when(database.isStateDiffStorageActive()).thenReturn(true);
    when(database.pruneStateDiffs(any()))
        .thenAnswer(
            invocation -> {
              final Consumer<StateDiffPruneReport> progress = invocation.getArgument(0);
              progress.accept(new StateDiffPruneReport(100, 64, 0));
              progress.accept(new StateDiffPruneReport(100, 90, 0));
              progress.accept(new StateDiffPruneReport(100, 90, 37));
              return new StateDiffPruneReport(100, 90, 37);
            });
    final StateDiffVerificationReport verification = soundReport();
    when(database.verifyStateDiffs()).thenReturn(verification);

    final PruneRun run = pruneStateDiffs(database);

    assertThat(run.exitCode()).isZero();
    assertThat(run.err()).isEmpty();
    assertThat(run.out())
        .isEqualTo(
            """
            Rebuilding the finalized state before anything is deleted
            Nodes read: 100, nodes deleted: 64, index entries deleted: 0
            Nodes read: 100, nodes deleted: 90, index entries deleted: 0
            Nodes read: 100, nodes deleted: 90, index entries deleted: 37
            Nodes read:                  100
            Nodes deleted:               90
            Index entries deleted:       37
            %s\
            The database can now start with --data-storage-mode=prune or \
            --data-storage-mode=minimal. Started in archive mode instead, it serves finalized \
            states from the finalized checkpoint on, and needs this command again before a start \
            in prune or minimal mode. Disk space is reclaimed as the database compacts, or at once \
            with `compact-db`.
            """
                .formatted(print(verification)));
  }

  @Test
  void pruneStateDiffsFailsWhenTheVerificationFindsAProblem() {
    final Database database = mock(Database.class);
    when(database.isStateDiffStorageActive()).thenReturn(true);
    when(database.pruneStateDiffs(any())).thenReturn(new StateDiffPruneReport(5, 0, 0));
    final StateDiffVerificationReport verification =
        report(
            List.of(),
            List.of(),
            List.of(),
            List.of(new CorruptNode(root(0x01), "undecodable")),
            Optional.of(List.of()),
            List.of(),
            List.of(),
            false);
    when(database.verifyStateDiffs()).thenReturn(verification);

    final PruneRun run = pruneStateDiffs(database);

    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.out()).endsWith(print(verification));
    assertThat(run.err())
        .isEqualTo(
            "The database still has the problems reported above: inspect them before starting the"
                + " node in prune or minimal mode.\n");
  }

  @Test
  void pruneStateDiffsWritesNothingWhenTheFinalizedStateCannotBeRebuilt() {
    final Database database = mock(Database.class);
    when(database.isStateDiffStorageActive()).thenReturn(true);
    final String failure =
        "Cannot prune state diff storage: Missing parent node "
            + root(0x20)
            + ". Nothing was written. Run `teku debug-tools db verify-state-diffs"
            + " --data-path=<data path> --network=<network>` to inspect.";
    when(database.pruneStateDiffs(any()))
        .thenThrow(DatabaseStorageException.unrecoverable(failure));

    final PruneRun run = pruneStateDiffs(database);

    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.out()).isEqualTo("Rebuilding the finalized state before anything is deleted\n");
    assertThat(run.err())
        .isEqualTo(
            failure
                + "\nUnless the message says nothing was written, the run stopped part way: run"
                + " this command again until it completes. No node starts on this database until"
                + " then.\n");
    verify(database, never()).verifyStateDiffs();
  }

  @Test
  void pruneStateDiffsGivesTheGuidanceWhenTheRunFailsUnexpectedly() {
    final Database database = mock(Database.class);
    when(database.isStateDiffStorageActive()).thenReturn(true);
    when(database.pruneStateDiffs(any())).thenThrow(new IllegalStateException("Write failed"));

    final PruneRun run = pruneStateDiffs(database);

    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.out()).isEqualTo("Rebuilding the finalized state before anything is deleted\n");
    assertThat(run.err())
        .startsWith("java.lang.IllegalStateException: Write failed\n")
        .endsWith(
            "\nUnless the message says nothing was written, the run stopped part way: run"
                + " this command again until it completes. No node starts on this database until"
                + " then.\n");
    verify(database, never()).verifyStateDiffs();
  }

  @Test
  void pruneStateDiffsRefusesADatabaseWithoutStateDiffStorage() {
    final Database database = mock(Database.class);

    final PruneRun run = pruneStateDiffs(database);

    assertThat(run.exitCode()).isEqualTo(2);
    assertThat(run.out()).isEmpty();
    assertThat(run.err()).isEqualTo("The database does not use state diff storage.\n");
    verify(database, never()).pruneStateDiffs(any());
  }

  /**
   * The command on a real archive database, opened as the debug tools open it: it ends clean, a
   * second run finds nothing to delete, and a node starts on it in prune mode.
   */
  @Test
  void pruneStateDiffsTurnsAnArchiveDatabaseIntoOneThatStartsInPruneMode() throws Exception {
    // One block per epoch: past epoch 32 the anchor's chain leaves most finalized nodes behind
    final StorageSystem archive =
        archiveWithOneBlockPerEpoch(TestSpecFactory.createMinimalPhase0(), 40, 36);

    final PruneRun first;
    try (final Database database = archive.reopenedOffline(StateStorageMode.ARCHIVE)) {
      first = pruneStateDiffs(database);
    }
    assertThat(first.exitCode()).describedAs(first.err()).isZero();
    assertThat(first.err()).isEmpty();
    assertThat(first.out())
        .startsWith("Rebuilding the finalized state before anything is deleted\n")
        .contains("No problems found.\n")
        .containsPattern("Nodes deleted: +[1-9]")
        .containsPattern("Index entries deleted: +[1-9]");

    final PruneRun second;
    try (final Database database = archive.reopenedOffline(StateStorageMode.ARCHIVE)) {
      second = pruneStateDiffs(database);
    }
    assertThat(second.exitCode()).isZero();
    assertThat(second.out())
        .contains("Nodes deleted:               0\n")
        .contains("Index entries deleted:       0\n");

    try (final StorageSystem prune = archive.restarted(StateStorageMode.PRUNE)) {
      assertThat(prune.database().verifyStateDiffs().hasProblems()).isFalse();
    }
  }

  /**
   * The command on a real archive database with a node to delete whose metadata cannot be decoded,
   * met in its second batch of deletions: it exits with 1 and a diagnostic rather than a stack
   * trace, the first batch stays deleted, the draining marker stays set and a node start is
   * refused.
   */
  @Test
  void pruneStateDiffsStopsWithADiagnosticAtANodeItCannotDelete() throws Exception {
    final Spec spec = TestSpecFactory.createMinimalPhase0();
    final StorageSystem archive = archiveWithOneBlockPerEpoch(spec, 100, 98);
    final Bytes32 undecodable;
    try (final Database database = archive.reopenedOffline(StateStorageMode.ARCHIVE)) {
      final List<Bytes32> deletable = StateDiffStorageFaults.unretainedNodesInScanOrder(database);
      assertThat(deletable).hasSizeGreaterThan(64);
      undecodable = deletable.get(64);
      StateDiffStorageFaults.makeMetadataUndecodable(database, undecodable);
    }

    final PruneRun run;
    try (final Database database = archive.reopenedOffline(StateStorageMode.ARCHIVE)) {
      run = pruneStateDiffs(database);
    }

    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.out())
        .startsWith("Rebuilding the finalized state before anything is deleted\n")
        .contains("nodes deleted: 64,")
        .doesNotContain("nodes deleted: 65");
    assertThat(run.err())
        .startsWith(
            "Cannot delete state diff node " + undecodable + ": its metadata cannot be decoded")
        .contains(
            "prune-state-diffs stopped after deleting 64 nodes in this run. The draining marker"
                + " stays set, so no node starts on this database, and running the command again"
                + " stops at the same node.")
        .contains(
            "The archive may be partly drained: the finalized states of the nodes that this or an"
                + " earlier run deleted are gone.")
        .contains(
            "The database is kept as it is for inspection, not wiped: inspect it with `teku"
                + " debug-tools db verify-state-diffs")
        .contains(
            "This is an archive database: a backup restores its history, while a fresh"
                + " checkpoint sync starts history at its checkpoint")
        .doesNotContain("\tat ")
        .doesNotContain("run this command again until it completes")
        .endsWith("\n")
        .hasLineCount(1);

    try (final Database database = archive.reopenedOffline(StateStorageMode.ARCHIVE)) {
      assertThat(StateDiffStorageFaults.isDraining(database)).isTrue();
      assertThat(StateDiffStorageFaults.storedNodeRoots(database)).contains(undecodable);
    }
    // The refused start says the command was interrupted, and that running it again does not help
    // when it stops at a node
    assertThatThrownBy(() -> archive.restarted(StateStorageMode.ARCHIVE))
        .hasStackTraceContaining("interrupted prune-state-diffs")
        .hasStackTraceContaining(
            "If the command stops at a node it cannot delete, running it again does not help: its"
                + " message says what to do instead.");
  }

  /**
   * The command on a real archive database whose finalized state cannot be rebuilt: it exits with 1
   * before writing anything.
   */
  @Test
  void pruneStateDiffsWritesNothingOnARealDatabaseWhoseFinalizedStateCannotBeRebuilt()
      throws Exception {
    final Spec spec = TestSpecFactory.createMinimalPhase0();
    final StorageSystem archive = archiveWithOneBlockPerEpoch(spec, 40, 36);
    final List<Bytes32> nodes;
    final Bytes32 lostLink;
    try (final Database database = archive.reopenedOffline(StateStorageMode.ARCHIVE)) {
      final Bytes32 anchor = database.getFinalizedCheckpoint().orElseThrow().getRoot();
      lostLink = StateDiffStorageFaults.parentNodeRoot(database, anchor);
      StateDiffStorageFaults.deleteNode(database, lostLink);
      nodes = StateDiffStorageFaults.storedNodeRoots(database);
    }

    final PruneRun run;
    try (final Database database = archive.reopenedOffline(StateStorageMode.ARCHIVE)) {
      run = pruneStateDiffs(database);
    }

    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.out()).isEqualTo("Rebuilding the finalized state before anything is deleted\n");
    assertThat(run.err())
        .startsWith("Cannot prune state diff storage: ")
        .contains(lostLink.toHexString())
        .contains("Nothing was written");
    try (final Database database = archive.reopenedOffline(StateStorageMode.ARCHIVE)) {
      assertThat(StateDiffStorageFaults.isDraining(database)).isFalse();
      assertThat(StateDiffStorageFaults.storedNodeRoots(database)).isEqualTo(nodes);
    }
  }

  /**
   * An archive database with one block per epoch, on its start slot, up to {@code headEpoch}, and
   * the checkpoint of {@code finalizedEpoch} finalized: every block has a node.
   */
  private static StorageSystem archiveWithOneBlockPerEpoch(
      final Spec spec, final int headEpoch, final int finalizedEpoch) {
    final StorageSystem archive =
        InMemoryStorageSystemBuilder.create()
            .specProvider(spec)
            .version(DatabaseVersion.V6)
            .storageMode(StateStorageMode.ARCHIVE)
            .stateDiffsEnabled(true)
            .build();
    archive.chainUpdater().initializeGenesis();
    for (int epoch = 1; epoch <= headEpoch; epoch++) {
      archive.chainUpdater().advanceChain(spec.computeStartSlotAtEpoch(UInt64.valueOf(epoch)));
    }
    archive.chainUpdater().finalizeEpoch(finalizedEpoch);
    return archive;
  }

  private static PruneRun pruneStateDiffs(final Database database) {
    final ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
    final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    final int exitCode;
    try (final PrintStream out = new PrintStream(outBytes, true, StandardCharsets.UTF_8);
        final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8)) {
      exitCode = DebugDbCommand.pruneStateDiffs(database, out, err);
    }
    return new PruneRun(exitCode, text(outBytes), text(errBytes));
  }

  private record PruneRun(int exitCode, String out, String err) {}

  private static StateDiffVerificationReport soundReport() {
    return report(
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        Optional.of(List.of()),
        List.of(),
        List.of(),
        false);
  }

  private static String text(final ByteArrayOutputStream bytes) {
    return bytes.toString(StandardCharsets.UTF_8).replace(System.lineSeparator(), "\n");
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
        Optional.empty(),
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
