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

package tech.pegasys.teku.spec.datastructures.interop;

import static com.google.common.base.Preconditions.checkNotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.units.bigints.UInt256;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.BLSSecretKey;
import tech.pegasys.teku.bls.keystore.pq.Erc8517Mnemonic;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecMilestone;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadHeader;
import tech.pegasys.teku.spec.datastructures.execution.ExecutionPayloadSummary;
import tech.pegasys.teku.spec.datastructures.operations.Deposit;
import tech.pegasys.teku.spec.datastructures.operations.DepositData;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.util.DepositGenerator;
import tech.pegasys.teku.spec.genesis.GenesisStateBuilderPq;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsBellatrix;
import tech.pegasys.teku.spec.signatures.xmss.PqDerivedKeys;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;
import tech.pegasys.teku.xmss.XmssPublicKey;

public class GenesisStateBuilder {

  // The withdrawal address of the mock validators of a network that upgrades to Izar
  public static final Bytes20 MOCK_WITHDRAWAL_ADDRESS =
      Bytes20.fromHexString("0x1111111111111111111111111111111111111111");

  private Spec spec;
  private boolean signDeposits = true;
  private UInt64 genesisTime = UInt64.ZERO;
  private Optional<ExecutionPayloadHeader> executionPayloadHeader = Optional.empty();
  private Optional<Erc8517Mnemonic> pqMnemonic = Optional.empty();
  private PqKeyRanges pqKeyRanges = PqKeyRanges.DEFAULT;
  private Bytes32 mockExecutionBlockHash = Bytes32.repeat((byte) 0x42);
  private UInt64 mockExecutionGasLimit = UInt64.ZERO;
  private final List<Deposit> genesisDeposits = new ArrayList<>();
  // The BLS secret key of each deposit's validator, which a PQ genesis derives its keys from
  private final List<Optional<BLSSecretKey>> depositSecretKeys = new ArrayList<>();

  public BeaconState build() {
    checkNotNull(spec, "Must provide a spec");

    // If our Genesis is post-Bellatrix, we must have a non-default Execution Payload Header (but we
    // should not override if one has been specified)
    if (executionPayloadHeader.isEmpty()
        && spec.getGenesisSpec().getMilestone().isGreaterThanOrEqualTo(SpecMilestone.CAPELLA)) {
      executionPayloadHeader = Optional.of(mockExecutionPayloadHeader());
    }

    final Bytes32 eth1BlockHash =
        executionPayloadHeader
            .map(ExecutionPayloadSummary::getBlockHash)
            .orElseGet(this::generateMockGenesisBlockHash);
    if (spec.getGenesisSpec().getMilestone().isGreaterThanOrEqualTo(SpecMilestone.IZAR)) {
      return buildPq(eth1BlockHash);
    }

    final BeaconState initialState =
        spec.initializeBeaconStateFromEth1(
            eth1BlockHash, genesisTime, genesisDeposits, executionPayloadHeader);
    return initialState.updated(state -> state.setGenesisTime(genesisTime));
  }

  public GenesisStateBuilder spec(final Spec spec) {
    this.spec = spec;
    return this;
  }

  public GenesisStateBuilder signDeposits(final boolean signDeposits) {
    this.signDeposits = signDeposits;
    return this;
  }

  public GenesisStateBuilder genesisTime(final long genesisTime) {
    return genesisTime(UInt64.valueOf(genesisTime));
  }

  public GenesisStateBuilder genesisTime(final UInt64 genesisTime) {
    this.genesisTime = genesisTime;
    return this;
  }

  public GenesisStateBuilder addValidator(final BLSKeyPair keyPair) {
    return addValidator(keyPair, spec.getGenesisSpecConfig().getMaxEffectiveBalance());
  }

  public GenesisStateBuilder addValidator(final BLSKeyPair keyPair, final UInt64 depositAmount) {
    return addValidator(
        keyPair,
        new DepositGenerator(spec, signDeposits)
            .createDepositData(keyPair, depositAmount, keyPair.getPublicKey()));
  }

  public GenesisStateBuilder addValidators(final List<BLSKeyPair> validatorKeys) {
    validatorKeys.forEach(this::addValidator);
    return this;
  }

  public GenesisStateBuilder addValidator(
      final BLSKeyPair keyPair, final Bytes20 withdrawalAddress) {
    return addValidator(
        keyPair,
        new DepositGenerator(spec, signDeposits)
            .createDepositData(
                keyPair, spec.getGenesisSpecConfig().getMaxEffectiveBalance(), withdrawalAddress));
  }

  public GenesisStateBuilder addValidator(
      final BLSKeyPair keyPair, final Bytes32 withdrawalCredentials) {
    return addValidator(
        keyPair,
        new DepositGenerator(spec, signDeposits)
            .createDepositData(
                keyPair,
                spec.getGenesisSpecConfig().getMaxEffectiveBalance(),
                withdrawalCredentials));
  }

  /** A validator given by its deposit alone; a PQ genesis cannot take it. */
  public GenesisStateBuilder addValidator(final DepositData depositData) {
    genesisDeposits.add(new Deposit(depositData));
    depositSecretKeys.add(Optional.empty());
    return this;
  }

  private GenesisStateBuilder addValidator(
      final BLSKeyPair keyPair, final DepositData depositData) {
    genesisDeposits.add(new Deposit(depositData));
    depositSecretKeys.add(Optional.of(keyPair.getSecretKey()));
    return this;
  }

  /**
   * Mock validators with BLS withdrawal credentials, or with {@link #MOCK_WITHDRAWAL_ADDRESS} on a
   * network that upgrades to Izar: only execution credentials can register PQ keys (EIP-8483), and
   * Izar exits every validator without a registration.
   */
  public GenesisStateBuilder addMockValidators(final int validatorCount) {
    final List<BLSKeyPair> keyPairs =
        new MockStartValidatorKeyPairFactory().generateKeyPairs(0, validatorCount);
    if (!upgradesToIzar()) {
      return addValidators(keyPairs);
    }
    keyPairs.forEach(keyPair -> addValidator(keyPair, MOCK_WITHDRAWAL_ADDRESS));
    return this;
  }

  private boolean upgradesToIzar() {
    checkNotNull(spec, "Must provide a spec");
    return spec.isMilestoneSupported(SpecMilestone.IZAR)
        && spec.getGenesisSpec().getMilestone().isLessThan(SpecMilestone.IZAR);
  }

  public GenesisStateBuilder executionPayloadHeader(
      final ExecutionPayloadHeader executionPayloadHeader) {
    this.executionPayloadHeader = Optional.of(executionPayloadHeader);
    return this;
  }

  public GenesisStateBuilder executionPayloadHeader(
      final Optional<ExecutionPayloadHeader> executionPayloadHeader) {
    this.executionPayloadHeader = executionPayloadHeader;
    return this;
  }

  /**
   * The block hash and gas limit of the mock execution payload header, when none is given: those of
   * the execution layer's genesis block, for a network with a real execution layer.
   */
  public GenesisStateBuilder mockExecutionGenesis(final Bytes32 blockHash, final UInt64 gasLimit) {
    this.mockExecutionBlockHash = blockHash;
    this.mockExecutionGasLimit = gasLimit;
    return this;
  }

  /**
   * A PQ genesis gives validator {@code i} the keys of account {@code i} of {@code mnemonic}
   * (ERC-8517) in place of those derived from its BLS secret key.
   */
  public GenesisStateBuilder pqMnemonic(final Erc8517Mnemonic mnemonic) {
    this.pqMnemonic = Optional.of(mnemonic);
    return this;
  }

  /**
   * A PQ genesis registers each validator's XMSS key over these leaves and VRF root over these
   * slots, which its validator clients must build their keys over.
   */
  public GenesisStateBuilder pqKeyRanges(final PqKeyRanges pqKeyRanges) {
    this.pqKeyRanges = pqKeyRanges;
    return this;
  }

  /**
   * A PQ genesis has no deposits (GenesisStateBuilderPq): each validator gets the XMSS key and VRF
   * root that Teku's validator client derives from its BLS secret key, or from its account of the
   * ERC-8517 mnemonic when one is set, over the devnet's ranges ({@link PqDerivedKeys}), with its
   * deposit's withdrawal credentials and amount. Building an XMSS key takes about a second, so the
   * validators' keys are built in parallel.
   */
  private BeaconState buildPq(final Bytes32 executionBlockHash) {
    final GenesisStateBuilderPq builder =
        new GenesisStateBuilderPq(spec)
            .genesisTime(genesisTime)
            .executionBlockHash(executionBlockHash)
            .gasLimit(
                executionPayloadHeader
                    .map(ExecutionPayloadHeader::getGasLimit)
                    .orElse(UInt64.ZERO));
    final List<PqGenesisKeys> keys =
        IntStream.range(0, genesisDeposits.size())
            .parallel()
            .mapToObj(this::derivePqGenesisKeys)
            .toList();
    for (int index = 0; index < genesisDeposits.size(); index++) {
      final DepositData depositData = genesisDeposits.get(index).getData();
      builder.addValidatorWithCredentials(
          keys.get(index).xmssPublicKey(),
          keys.get(index).vrfRoot(),
          depositData.getWithdrawalCredentials(),
          depositData.getAmount());
    }
    return builder.build();
  }

  private PqGenesisKeys derivePqGenesisKeys(final int depositIndex) {
    if (pqMnemonic.isPresent()) {
      return pqGenesisKeys(pqMnemonic.get().validatorSeeds(depositIndex));
    }
    final BLSSecretKey secretKey =
        depositSecretKeys
            .get(depositIndex)
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "A PQ genesis derives each validator's keys from its BLS secret key, but"
                            + " validator "
                            + depositIndex
                            + " was given by its deposit only"));
    return pqGenesisKeys(PqValidatorSeeds.deriveFromBlsSecretKey(secretKey.toBytes()));
  }

  private PqGenesisKeys pqGenesisKeys(final PqValidatorSeeds seeds) {
    return new PqGenesisKeys(
        PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), pqKeyRanges),
        PqDerivedKeys.vrfRoot(seeds.vrfSeed(), pqKeyRanges));
  }

  private record PqGenesisKeys(XmssPublicKey xmssPublicKey, Bytes vrfRoot) {}

  private Bytes32 generateMockGenesisBlockHash() {
    return mockExecutionBlockHash;
  }

  private ExecutionPayloadHeader mockExecutionPayloadHeader() {
    return SchemaDefinitionsBellatrix.required(spec.getGenesisSchemaDefinitions())
        .getExecutionPayloadHeaderSchema()
        .createExecutionPayloadHeader(
            b -> {
              b.blockHash(generateMockGenesisBlockHash());
              b.parentHash(Bytes32.ZERO);
              b.feeRecipient(Bytes20.ZERO);
              b.stateRoot(Bytes32.ZERO);
              b.receiptsRoot(Bytes32.ZERO);
              b.logsBloom(Bytes.repeat((byte) 0x00, 256));
              b.prevRandao(Bytes32.ZERO);
              b.blockNumber(UInt64.ZERO);
              b.gasLimit(mockExecutionGasLimit);
              b.gasUsed(UInt64.ZERO);
              b.timestamp(UInt64.ZERO);
              b.extraData(Bytes.repeat((byte) 0x00, 20));
              b.baseFeePerGas(UInt256.ZERO);
              b.transactionsRoot(Bytes32.ZERO);
              // Capella
              b.withdrawalsRoot(() -> Bytes32.ZERO);
              // Deneb
              b.blobGasUsed(() -> UInt64.ZERO);
              b.excessBlobGas(() -> UInt64.ZERO);
              // Gloas
              b.blockAccessListRoot(() -> Bytes32.ZERO);
              b.slotNumber(() -> UInt64.ZERO);
            });
  }
}
