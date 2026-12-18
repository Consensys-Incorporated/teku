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

package tech.pegasys.teku.spec.datastructures.execution;

import static tech.pegasys.teku.infrastructure.crypto.Hash.keccak256;
import static tech.pegasys.teku.infrastructure.crypto.Hash.sha256;

import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.hyperledger.besu.datatypes.Address;
import org.hyperledger.besu.datatypes.GWei;
import org.hyperledger.besu.datatypes.Hash;
import org.hyperledger.besu.ethereum.core.Util;
import org.hyperledger.besu.ethereum.mainnet.BodyValidation;
import org.hyperledger.besu.ethereum.rlp.BytesValueRLPOutput;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.epbs.versions.gloas.ExecutionPayloadEnvelope;
import tech.pegasys.teku.spec.datastructures.execution.versions.capella.Withdrawal;
import tech.pegasys.teku.spec.datastructures.execution.versions.gloas.ExecutionPayloadGloas;

public class ExecutionPayloadBlockHashCalculator {

  private static final UInt64 DIFFICULTY = UInt64.ZERO;
  private static final Bytes NONCE = Bytes.wrap(new byte[8]);

  public static Bytes32 computeGloasBlockHash(
      final ExecutionPayloadEnvelope executionPayloadEnvelope,
      final ExecutionRequestsDataCodec executionRequestsDataCodec) {
    return computeGloasBlockHash(
        executionPayloadEnvelope.getPayload(),
        executionPayloadEnvelope.getExecutionRequests(),
        executionPayloadEnvelope.getParentBeaconBlockRoot(),
        executionRequestsDataCodec);
  }

  /**
   * The envelope's builder index and beacon block root are not part of the block hash.
   *
   * <p>The header is RLP-encoded here field by field, as the spec does, and not through Besu's
   * {@code BlockHeaderBuilder}, which does not accept a block number, gas limit or gas used of 2^63
   * or more.
   */
  public static Bytes32 computeGloasBlockHash(
      final ExecutionPayload executionPayload,
      final ExecutionRequests executionRequests,
      final Bytes32 parentBeaconBlockRoot,
      final ExecutionRequestsDataCodec executionRequestsDataCodec) {
    final ExecutionPayloadGloas payload = ExecutionPayloadGloas.required(executionPayload);
    final BytesValueRLPOutput header = new BytesValueRLPOutput();
    header.startList();
    header.writeBytes(payload.getParentHash());
    header.writeBytes(Hash.EMPTY_LIST_HASH.getBytes());
    header.writeBytes(payload.getFeeRecipient().getWrappedBytes());
    header.writeBytes(payload.getStateRoot());
    header.writeBytes(computeTransactionsRoot(payload).getBytes());
    header.writeBytes(payload.getReceiptsRoot());
    header.writeBytes(payload.getLogsBloom());
    writeScalar(header, DIFFICULTY);
    writeScalar(header, payload.getBlockNumber());
    writeScalar(header, payload.getGasLimit());
    writeScalar(header, payload.getGasUsed());
    writeScalar(header, payload.getTimestamp());
    header.writeBytes(payload.getExtraData());
    header.writeBytes(payload.getPrevRandao());
    header.writeBytes(NONCE);
    header.writeUInt256Scalar(payload.getBaseFeePerGas());
    header.writeBytes(computeWithdrawalsRoot(payload).getBytes());
    writeScalar(header, payload.getBlobGasUsed());
    writeScalar(header, payload.getExcessBlobGas());
    header.writeBytes(parentBeaconBlockRoot);
    header.writeBytes(
        computeRequestsHash(executionRequestsDataCodec.encode(executionRequests)).getBytes());
    header.writeBytes(BodyValidation.balHash(payload.getBlockAccessList().getBytes()).getBytes());
    writeScalar(header, payload.getSlotNumber());
    header.endList();
    return keccak256(header.encoded());
  }

  /**
   * A uint64 as an RLP scalar: big-endian, unsigned, without leading zeros. {@code writeLongScalar}
   * keeps all 64 bits of a long whose high bit is set.
   */
  private static void writeScalar(final BytesValueRLPOutput rlpOutput, final UInt64 value) {
    rlpOutput.writeLongScalar(value.longValue());
  }

  private static Hash computeTransactionsRoot(final ExecutionPayloadGloas executionPayloadGloas) {
    return Util.getRootFromListOfBytes(
        executionPayloadGloas.getTransactions().stream().map(Transaction::getBytes).toList());
  }

  private static Hash computeWithdrawalsRoot(final ExecutionPayloadGloas executionPayloadGloas) {
    return BodyValidation.withdrawalsRoot(
        executionPayloadGloas.getWithdrawals().stream()
            .map(ExecutionPayloadBlockHashCalculator::toBesuWithdrawal)
            .toList());
  }

  private static org.hyperledger.besu.ethereum.core.Withdrawal toBesuWithdrawal(
      final Withdrawal withdrawal) {
    return new org.hyperledger.besu.ethereum.core.Withdrawal(
        org.apache.tuweni.units.bigints.UInt64.valueOf(withdrawal.getIndex().bigIntegerValue()),
        org.apache.tuweni.units.bigints.UInt64.valueOf(
            withdrawal.getValidatorIndex().bigIntegerValue()),
        Address.wrap(withdrawal.getAddress().getWrappedBytes()),
        GWei.of(withdrawal.getAmount().bigIntegerValue()));
  }

  private static Hash computeRequestsHash(final List<Bytes> executionRequestsData) {
    // EIP-7685 commits to opaque request groups, including types unknown to Besu.
    final Bytes[] requestHashes =
        executionRequestsData.stream()
            .filter(request -> request.size() > 1)
            .map(request -> sha256(request))
            .toArray(Bytes[]::new);
    return Hash.wrap(sha256(Bytes.concatenate(requestHashes)));
  }
}
