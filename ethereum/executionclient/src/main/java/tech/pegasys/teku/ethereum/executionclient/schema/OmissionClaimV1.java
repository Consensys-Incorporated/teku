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

package tech.pegasys.teku.ethereum.executionclient.schema;

import static com.google.common.base.Preconditions.checkNotNull;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import java.util.Objects;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.ethereum.executionclient.serialization.Bytes32Deserializer;
import tech.pegasys.teku.ethereum.executionclient.serialization.BytesSerializer;
import tech.pegasys.teku.ethereum.executionclient.serialization.UInt64AsHexDeserializer;
import tech.pegasys.teku.ethereum.executionclient.serialization.UInt64AsHexSerializer;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaim;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.OmissionClaimSchema;

public class OmissionClaimV1 {
  @JsonSerialize(using = BytesSerializer.class)
  @JsonDeserialize(using = Bytes32Deserializer.class)
  public final Bytes32 transactionHash;

  @JsonSerialize(using = UInt64AsHexSerializer.class)
  @JsonDeserialize(using = UInt64AsHexDeserializer.class)
  public final UInt64 evaluationIndex;

  public OmissionClaimV1(
      final @JsonProperty("transactionHash") Bytes32 transactionHash,
      final @JsonProperty("evaluationIndex") UInt64 evaluationIndex) {
    this.transactionHash = checkNotNull(transactionHash, "transactionHash");
    this.evaluationIndex = checkNotNull(evaluationIndex, "evaluationIndex");
  }

  public static OmissionClaimV1 fromInternalOmissionClaim(final OmissionClaim claim) {
    return new OmissionClaimV1(claim.getTransactionHash(), claim.getEvaluationIndex());
  }

  public OmissionClaim asInternalOmissionClaim(final OmissionClaimSchema schema) {
    return schema.create(transactionHash, evaluationIndex);
  }

  @Override
  public boolean equals(final Object other) {
    if (this == other) {
      return true;
    }
    if (other == null || getClass() != other.getClass()) {
      return false;
    }
    final OmissionClaimV1 that = (OmissionClaimV1) other;
    return transactionHash.equals(that.transactionHash)
        && evaluationIndex.equals(that.evaluationIndex);
  }

  @Override
  public int hashCode() {
    return Objects.hash(transactionHash, evaluationIndex);
  }
}
