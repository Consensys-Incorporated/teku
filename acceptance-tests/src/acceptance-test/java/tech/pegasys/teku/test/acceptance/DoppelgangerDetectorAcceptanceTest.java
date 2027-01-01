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

package tech.pegasys.teku.test.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.common.io.Resources;
import java.io.IOException;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.test.acceptance.dsl.AcceptanceTestBase;
import tech.pegasys.teku.test.acceptance.dsl.BesuNode;
import tech.pegasys.teku.test.acceptance.dsl.GenesisGenerator;
import tech.pegasys.teku.test.acceptance.dsl.TekuBeaconNode;
import tech.pegasys.teku.test.acceptance.dsl.TekuNodeConfigBuilder;
import tech.pegasys.teku.test.acceptance.dsl.TekuValidatorNode;
import tech.pegasys.teku.test.acceptance.dsl.tools.ValidatorKeysApi;
import tech.pegasys.teku.test.acceptance.dsl.tools.deposits.ValidatorKeystores;

public class DoppelgangerDetectorAcceptanceTest extends AcceptanceTestBase {

  private static final URL JWT_FILE = Resources.getResource("auth/ee-jwt-secret.hex");

  private final String networkName = "less-swift";

  private BesuNode eth1Node;

  @BeforeEach
  void setUp() {
    eth1Node =
        createBesuNode(
            config ->
                config
                    .withMergeSupport()
                    .withGenesisFile("besu/preMergeGenesis.json")
                    .withJwtTokenAuthorization(JWT_FILE));
  }

  @Test
  void shouldDetectDoppelgangersViaKeyManagerApiForKeystoresWithValidPassword() throws Exception {
    eth1Node.start();

    final ValidatorKeystores validatorKeystores =
        createValidatorKeyGenerator().generateValidatorKeys(2);

    final GenesisGenerator.InitialStateData genesis =
        createGenesisGenerator().network(networkName).validatorKeys(validatorKeystores).generate();

    final String defaultFeeRecipient = "0xFE3B557E8Fb62b89F4916B721be55cEb828dBd73";
    final TekuBeaconNode beaconNode =
        createTekuBeaconNode(
            configureBeaconNode(eth1Node)
                .withValidatorLivenessTracking()
                .withJwtSecretFile(JWT_FILE)
                .withBellatrixEpoch(UInt64.ONE)
                .withTerminalBlockHash(DEFAULT_EL_GENESIS_HASH, 0)
                .withValidatorProposerDefaultFeeRecipient(defaultFeeRecipient)
                .withInitialState(genesis)
                .build());

    final TekuValidatorNode firstValidatorClient =
        createValidatorNode(
            TekuNodeConfigBuilder.createValidatorClient()
                .withValidatorApiEnabled()
                .withValidatorProposerDefaultFeeRecipient(defaultFeeRecipient)
                .withInteropModeDisabled()
                .withBeaconNodes(beaconNode)
                .withNetwork("auto")
                .withDoppelgangerDetectionEnabled()
                .build());
    final ValidatorKeysApi api = firstValidatorClient.getValidatorKeysApi();

    beaconNode.start();
    firstValidatorClient.start();

    api.assertLocalValidatorListing(Collections.emptyList());
    final String incorrectPassword = "incorrectPassword";

    // Only the validator with the valid password is imported
    api.addLocalValidatorsAndExpect(
        validatorKeystores,
        List.of(validatorKeystores.getPasswords().getFirst(), incorrectPassword),
        List.of("imported", "error"),
        Optional.of(
            List.of(
                "",
                "Invalid keystore password for public key: "
                    + validatorKeystores.getPublicKeys().get(1).toAbbreviatedString())));

    // Perform doppelganger check for the valid imported validator only
    firstValidatorClient.waitForLogMessageContaining(
        "Doppelganger detection: Starting Key Manager import checks. Keys to check: 1.");
    firstValidatorClient.waitForLogMessageContaining(
        "Doppelganger detection: Initial Key Manager import check finished."
            + " Cleared to start performing duties: 1. Still waiting for clearance: 0."
            + " Recent validator activity detected: 0.");

    final TekuValidatorNode secondValidatorClient =
        createValidatorNode(
            TekuNodeConfigBuilder.createValidatorClient()
                .withValidatorApiEnabled()
                .withValidatorProposerDefaultFeeRecipient(defaultFeeRecipient)
                .withInteropModeDisabled()
                .withBeaconNodes(beaconNode)
                .withNetwork("auto")
                .withDoppelgangerDetectionEnabled()
                .build());

    final ValidatorKeysApi secondApi = secondValidatorClient.getValidatorKeysApi();

    secondValidatorClient.start();

    secondApi.assertLocalValidatorListing(Collections.emptyList());

    secondApi.addLocalValidatorsAndExpect(validatorKeystores, "imported");

    secondValidatorClient.waitForLogMessageContaining(
        "Doppelganger detection: Detected recent validator activity for Key Manager keys");
    secondValidatorClient.waitForLogMessageContaining("This alert does not trigger a shutdown.");

    firstValidatorClient.stop();
    secondValidatorClient.stop();

    beaconNode.stop();
    eth1Node.stop();
  }

  @Test
  void shouldDetectDoppelgangersAtStartUp() throws Exception {

    eth1Node.start();

    final ValidatorKeystores keyStore = createValidatorKeyGenerator().generateValidatorKeys(2);

    final GenesisGenerator.InitialStateData genesis =
        createGenesisGenerator().network(networkName).validatorKeys(keyStore).generate();

    final TekuBeaconNode firstNode =
        createTekuBeaconNode(
            configureBeaconNode(eth1Node)
                .withInitialState(genesis)
                .withReadOnlyKeystorePath(keyStore)
                .build());
    firstNode.start();

    firstNode.waitForOwnedValidatorCount(2);
    firstNode.waitForGenesis();

    firstNode.waitForEpochAtOrAbove(2);

    final TekuBeaconNode secondNode =
        createTekuBeaconNode(
            configureBeaconNode(eth1Node)
                .withPeers(firstNode)
                .withInitialState(genesis)
                .withReadOnlyKeystorePath(keyStore)
                .withDoppelgangerDetectionEnabled()
                .build());

    secondNode.start();

    secondNode.waitForLogMessageContaining(
        "Doppelganger detection: Detected recent validator activity for configured keys");
    secondNode.waitForLogMessageContaining("Shutting down Teku to prevent duplicate signing.");

    secondNode.stop();
    eth1Node.stop();
  }

  @Test
  void shouldKeepDutiesDisabledUntilDoppelgangerDetectionResumes() throws Exception {
    eth1Node.start();

    final ValidatorKeystores beaconNodeKeystores =
        createValidatorKeyGenerator().generateValidatorKeys(3);
    final ValidatorKeystores validatorClientKeystores =
        createValidatorKeyGenerator().generateValidatorKeys(1);
    final ValidatorKeystores allValidatorKeystores =
        ValidatorKeystores.add(beaconNodeKeystores, validatorClientKeystores);

    final GenesisGenerator.InitialStateData genesis =
        createGenesisGenerator()
            .network(networkName)
            .validatorKeys(allValidatorKeystores)
            .generate();

    final TekuBeaconNode beaconNode =
        createTekuBeaconNode(
            configureBeaconNode(eth1Node)
                .withInitialState(genesis)
                .withReadOnlyKeystorePath(beaconNodeKeystores)
                .withValidatorLivenessTracking()
                .build());
    final TekuValidatorNode validatorClient =
        createValidatorNode(
            TekuNodeConfigBuilder.createValidatorClient()
                .withInteropModeDisabled()
                .withBeaconNodes(beaconNode)
                .withNetwork(networkName)
                .withReadOnlyKeystorePath(validatorClientKeystores)
                .withDoppelgangerDetectionEnabled()
                .build());

    validatorClient.start();

    validatorClient.waitForLogMessageContaining(
        "Doppelganger detection: No loaded validators are cleared to start performing duties.");
    validatorClient.waitForLogMessageContaining(
        "Doppelganger detection: Waiting for the beacon node to report validator indices.");
    assertThat(validatorClient.getFilteredOutputContaining("Published attestation")).isEmpty();

    beaconNode.start();

    validatorClient.waitForLogMessageContaining(
        "Doppelganger detection: Validators cleared to start performing duties: 1.");
    validatorClient.waitForLogMessageContaining("Published attestation");

    validatorClient.stop();
    beaconNode.stop();
    eth1Node.stop();
  }

  private TekuNodeConfigBuilder configureBeaconNode(final BesuNode eth1Node) throws IOException {
    return TekuNodeConfigBuilder.createBeaconNode()
        .withDepositsFrom(eth1Node)
        .withRealNetwork()
        .withExecutionEngine(eth1Node)
        .withNetwork(networkName);
  }
}
