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

package tech.pegasys.teku;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tech.pegasys.teku.spec.config.SpecConfig;

/**
 * A PQ interop node on the minimal preset, run as a process of its own: a node cannot start twice
 * in one JVM, as its JVM metrics are registered globally. Its 64 genesis validators get the keys
 * Teku derives from their interop BLS keys, and it signs for those it owns with real XMSS keys. On
 * a network that upgrades to Izar, the execution layer stub registers those keys in Heze.
 */
class PqNodeProcess {

  static final int VALIDATOR_COUNT = 64;
  static final int SLOTS_PER_EPOCH = 8;
  // A third of minimal's 6 s: the first finality, of epoch 2 at the start of epoch 4, comes about a
  // minute after genesis
  static final int SLOT_DURATION_MS = 2000;
  // Big enough for a test's signatures and slots, small enough that a node builds all its keys and
  // VRF trees in under a second, where the network's defaults take about 1.25 s per validator
  private static final String XMSS_LEAVES = "0:1023";
  private static final String VRF_SLOTS = "0:4095";
  private static final String LEAF_COUNTER_SUFFIX = ".xmss-leaf-counter";
  private static final HttpClient HTTP_CLIENT = HttpClient.newHttpClient();
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

  private final Path dataPath;
  private final List<String> args;
  private final int restApiPort;
  private Process process;

  PqNodeProcess(
      final Path dataPath,
      final long genesisTime,
      final int ownedStartIndex,
      final int ownedCount,
      final List<String> extraArgs)
      throws IOException {
    this(
        dataPath,
        genesisTime,
        ownedStartIndex,
        ownedCount,
        List.of("--Xnetwork-izar-fork-epoch=0"),
        // No blobs: the stub's blob proofs would make every block late
        "unsafe-test-stub:blobs=0",
        extraArgs);
  }

  /** A node owning every validator, on Gloas from genesis, Heze at epoch 1 and Izar at another. */
  static PqNodeProcess upgradingToIzar(
      final Path dataPath, final long genesisTime, final long izarForkEpoch) throws IOException {
    return new PqNodeProcess(
        dataPath,
        genesisTime,
        0,
        VALIDATOR_COUNT,
        List.of(
            "--Xnetwork-altair-fork-epoch=0",
            "--Xnetwork-bellatrix-fork-epoch=0",
            "--Xnetwork-capella-fork-epoch=0",
            "--Xnetwork-deneb-fork-epoch=0",
            "--Xnetwork-electra-fork-epoch=0",
            "--Xnetwork-fulu-fork-epoch=0",
            "--Xnetwork-gloas-fork-epoch=0",
            "--Xnetwork-heze-fork-epoch=1",
            "--Xnetwork-izar-fork-epoch=" + izarForkEpoch),
        "unsafe-test-stub:blobs=0:pq-registrations",
        List.of());
  }

  private PqNodeProcess(
      final Path dataPath,
      final long genesisTime,
      final int ownedStartIndex,
      final int ownedCount,
      final List<String> forkArgs,
      final String engineEndpoint,
      final List<String> extraArgs)
      throws IOException {
    this.dataPath = dataPath;
    this.restApiPort = freePort();
    final List<String> nodeArgs = new ArrayList<>();
    nodeArgs.add("--network=" + writeNetworkConfig(dataPath));
    nodeArgs.addAll(forkArgs);
    nodeArgs.addAll(
        List.of(
            "--Xinterop-enabled=true",
            "--Xinterop-genesis-time=" + genesisTime,
            "--Xinterop-number-of-validators=" + VALIDATOR_COUNT,
            "--Xinterop-owned-validator-start-index=" + ownedStartIndex,
            "--Xinterop-owned-validator-count=" + ownedCount,
            // The interop genesis or the stub registers the keys built over these ranges
            "--xmss-leaves=" + XMSS_LEAVES,
            "--vrf-slots=" + VRF_SLOTS,
            "--ee-endpoint=" + engineEndpoint,
            "--p2p-enabled=true",
            "--p2p-interface=127.0.0.1",
            "--p2p-advertised-ip=127.0.0.1",
            "--p2p-port=" + freePort(),
            "--Xp2p-quic-enabled=false",
            "--p2p-discovery-enabled=false",
            "--Xstartup-target-peer-count=0",
            "--data-path=" + dataPath.resolve("data"),
            "--validators-proposer-default-fee-recipient=0x0000000000000000000000000000000000000001",
            "--log-destination=CONSOLE",
            "--rest-api-enabled=true",
            "--rest-api-port=" + restApiPort,
            "--metrics-enabled=false"));
    nodeArgs.addAll(extraArgs);
    this.args = List.copyOf(nodeArgs);
  }

  void start(final String logName) throws IOException {
    final List<String> command = new ArrayList<>();
    command.add(ProcessHandle.current().info().command().orElseThrow());
    command.add("--enable-native-access=ALL-UNNAMED");
    command.add("-cp");
    command.add(System.getProperty("java.class.path"));
    command.add(Teku.class.getName());
    command.addAll(args);
    Files.createDirectories(dataPath);
    process =
        new ProcessBuilder(command)
            .redirectErrorStream(true)
            .redirectOutput(dataPath.resolve(logName).toFile())
            .start();
  }

  /** Stops the node as SIGTERM would, through its shutdown hook. */
  void stop() throws InterruptedException {
    if (process == null) {
      return;
    }
    process.destroy();
    if (!process.waitFor(1, TimeUnit.MINUTES)) {
      process.destroyForcibly().waitFor();
    }
    process = null;
  }

  /** Waits for a node that refuses to start. */
  boolean exits(final long timeout, final TimeUnit unit) throws InterruptedException {
    return process.waitFor(timeout, unit);
  }

  Path validatorDataPath() {
    return dataPath.resolve("data").resolve("validator");
  }

  /** The base URL of this node's Beacon API, for another node to checkpoint sync from. */
  String restApiUrl() {
    return "http://127.0.0.1:" + restApiPort;
  }

  JsonNode getData(final String path) throws IOException, InterruptedException {
    final Optional<JsonNode> data = getDataIfFound(path);
    assertThat(data).describedAs("GET %s", path).isPresent();
    return data.orElseThrow();
  }

  /** The response's {@code data}, or empty when the node answers 404. */
  Optional<JsonNode> getDataIfFound(final String path) throws IOException, InterruptedException {
    final HttpResponse<String> response =
        HTTP_CLIENT.send(
            HttpRequest.newBuilder(URI.create(restApiUrl() + path))
                .timeout(Duration.ofSeconds(10))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() == 404) {
      return Optional.empty();
    }
    assertThat(response.statusCode()).describedAs("GET %s", path).isEqualTo(200);
    return Optional.of(OBJECT_MAPPER.readTree(response.body()).get("data"));
  }

  String log(final String logName) throws IOException {
    return Files.readString(dataPath.resolve(logName));
  }

  /** The epoch of the head state's {@code finalized} or {@code current_justified} checkpoint. */
  long checkpointEpoch(final String checkpoint) throws IOException, InterruptedException {
    return getData("/eth/v1/beacon/states/head/finality_checkpoints")
        .get(checkpoint)
        .get("epoch")
        .asLong();
  }

  String finalizedRoot() throws IOException, InterruptedException {
    return getData("/eth/v1/beacon/states/head/finality_checkpoints")
        .get("finalized")
        .get("root")
        .asText();
  }

  /** This node's libp2p address on the loopback interface, for another node to dial. */
  String loopbackMultiaddr() throws IOException, InterruptedException {
    final JsonNode identity = getData("/eth/v1/node/identity");
    return identity.get("p2p_addresses").get(0).asText();
  }

  /** Each owned validator's next XMSS leaf, by its counter file. */
  Map<Path, Long> leafCounters() throws IOException {
    final Path slashingProtection = validatorDataPath().resolve("slashprotection");
    try (Stream<Path> files = Files.list(slashingProtection)) {
      return files
          .filter(file -> file.getFileName().toString().endsWith(LEAF_COUNTER_SUFFIX))
          .collect(Collectors.toMap(file -> file, PqNodeProcess::nextLeafIndex));
    }
  }

  private static long nextLeafIndex(final Path counterFile) {
    try {
      final String content = Files.readString(counterFile).trim();
      return Long.parseLong(content.substring(content.indexOf(':') + 1).trim());
    } catch (final IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Teku's minimal config with {@link #SLOT_DURATION_MS}, which no option sets. */
  private static Path writeNetworkConfig(final Path dataPath) throws IOException {
    final String minimal;
    try (InputStream config = SpecConfig.class.getResourceAsStream("configs/minimal.yaml")) {
      minimal = new String(config.readAllBytes(), StandardCharsets.UTF_8);
    }
    final String network =
        minimal.replaceFirst("(?m)^SLOT_DURATION_MS: .*$", "SLOT_DURATION_MS: " + SLOT_DURATION_MS);
    assertThat(network).isNotEqualTo(minimal);
    Files.createDirectories(dataPath);
    return Files.writeString(dataPath.resolve("network.yaml"), network);
  }

  private static int freePort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
