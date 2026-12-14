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

package tech.pegasys.teku.spec.datastructures.epbs.versions.gloas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.constants.PqConstants;
import tech.pegasys.teku.spec.datastructures.type.SszXmssSignatureSchema;
import tech.pegasys.teku.spec.schemas.registry.SchemaRegistry;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.xmss.XmssSignature;

// The PQ milestone does not use XMSS-signed containers yet, so their schemas are built here
class XmssSignedEpbsContainersTest {

  private final Spec spec = TestSpecFactory.createMinimalHeze();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final SchemaRegistry registry = spec.getGenesisSchemaDefinitions().getSchemaRegistry();

  @Test
  void bidRoundTripsWithAnXmssSignature() {
    final SignedExecutionPayloadBidSchema schema =
        new SignedExecutionPayloadBidSchema(
            registry, "SignedExecutionPayloadBidPq", SszXmssSignatureSchema.INSTANCE);
    final XmssSignature signature = randomXmssSignature();
    final SignedExecutionPayloadBid bid =
        schema.create(dataStructureUtil.randomExecutionPayloadBid(), signature);

    final SignedExecutionPayloadBid decoded = schema.sszDeserialize(bid.sszSerialize());

    assertThat(decoded).isEqualTo(bid);
    assertThat(decoded.isXmssSigned()).isTrue();
    assertThat(decoded.getXmssSignature()).isEqualTo(signature);
    assertThatThrownBy(decoded::getSignature).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(
            () ->
                schema.create(
                    dataStructureUtil.randomExecutionPayloadBid(),
                    dataStructureUtil.randomSignature()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void selfBuiltBidCanCarryTheAllZeroXmssSignature() {
    final SignedExecutionPayloadBidSchema schema =
        new SignedExecutionPayloadBidSchema(
            registry, "SignedExecutionPayloadBidPq", SszXmssSignatureSchema.INSTANCE);
    final SignedExecutionPayloadBid bid =
        schema.create(dataStructureUtil.randomExecutionPayloadBid(), XmssSignature.empty());

    assertThat(bid.getXmssSignature().isEmpty()).isTrue();
    assertThat(schema.sszDeserialize(bid.sszSerialize()).getXmssSignature().toBytes().isZero())
        .isTrue();
  }

  @Test
  void selfBuiltBidTakesTheEmptySignatureOfItsKind() {
    final SignedExecutionPayloadBidSchema xmssSchema =
        new SignedExecutionPayloadBidSchema(
            registry, "SignedExecutionPayloadBidPq", SszXmssSignatureSchema.INSTANCE);
    final SignedExecutionPayloadBidSchema blsSchema =
        dataStructureUtil.randomSignedExecutionPayloadBid().getSchema();
    final ExecutionPayloadBid message = dataStructureUtil.randomExecutionPayloadBid();

    final SignedExecutionPayloadBid xmssSelfBuilt = xmssSchema.createSelfBuilt(message);
    final SignedExecutionPayloadBid blsSelfBuilt = blsSchema.createSelfBuilt(message);

    assertThat(xmssSelfBuilt.getXmssSignature()).isEqualTo(XmssSignature.empty());
    assertThat(xmssSelfBuilt.hasSelfBuildSignature()).isTrue();
    assertThat(blsSelfBuilt.getSignature().isInfinity()).isTrue();
    assertThat(blsSelfBuilt.hasSelfBuildSignature()).isTrue();
    assertThat(xmssSchema.create(message, randomXmssSignature()).hasSelfBuildSignature()).isFalse();
    assertThat(dataStructureUtil.randomSignedExecutionPayloadBid().hasSelfBuildSignature())
        .isFalse();
  }

  @Test
  void blsSignedBidIsUnchanged() {
    final SignedExecutionPayloadBid bid = dataStructureUtil.randomSignedExecutionPayloadBid();
    final SignedExecutionPayloadBidSchema schema = bid.getSchema();

    assertThat(bid.isXmssSigned()).isFalse();
    assertThat(schema.isXmssSigned()).isFalse();
    assertThat(schema.sszDeserialize(bid.sszSerialize()).getSignature())
        .isEqualTo(bid.getSignature());
    assertThatThrownBy(bid::getXmssSignature).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(
            () ->
                schema.create(dataStructureUtil.randomExecutionPayloadBid(), randomXmssSignature()))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void envelopeRoundTripsWithAnXmssSignatureAndItsSlotIsFound() {
    final SignedExecutionPayloadEnvelopeSchema schema =
        new SignedExecutionPayloadEnvelopeSchema(
            registry, "SignedExecutionPayloadEnvelopePq", SszXmssSignatureSchema.INSTANCE);
    final XmssSignature signature = randomXmssSignature();
    final ExecutionPayloadEnvelope message =
        dataStructureUtil.randomExecutionPayloadEnvelope(UInt64.valueOf(77));
    final SignedExecutionPayloadEnvelope envelope = schema.create(message, signature);

    final Bytes ssz = envelope.sszSerialize();
    final SignedExecutionPayloadEnvelope decoded = schema.sszDeserialize(ssz);

    assertThat(decoded).isEqualTo(envelope);
    assertThat(decoded.getXmssSignature()).isEqualTo(signature);
    assertThat(ssz.size())
        .isEqualTo(4 + PqConstants.XMSS_SIGNATURE_SIZE + message.sszSerialize().size());
    assertThat(ExecutionPayloadEnvelopeInvariants.extractSignedExecutionPayloadEnvelopeSlot(ssz))
        .isEqualTo(
            ExecutionPayloadEnvelopeInvariants.extractSignedExecutionPayloadEnvelopeSlot(
                dataStructureUtil.randomSignedExecutionPayloadEnvelope(77).sszSerialize()));
    assertThatThrownBy(decoded::getSignature).isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void preferencesRoundTripWithAnXmssSignature() {
    final SignedProposerPreferencesSchema schema =
        new SignedProposerPreferencesSchema(
            registry, "SignedProposerPreferencesPq", SszXmssSignatureSchema.INSTANCE);
    final XmssSignature signature = randomXmssSignature();
    final SignedProposerPreferences preferences =
        schema.create(dataStructureUtil.randomProposerPreferences(), signature);

    final SignedProposerPreferences decoded = schema.sszDeserialize(preferences.sszSerialize());

    assertThat(decoded).isEqualTo(preferences);
    assertThat(decoded.getXmssSignature()).isEqualTo(signature);
    assertThatThrownBy(decoded::getSignature).isInstanceOf(UnsupportedOperationException.class);
    assertThat(dataStructureUtil.randomSignedProposerPreferences().isXmssSigned()).isFalse();
  }

  @Test
  void ptcMessageRoundTripsWithAnXmssSignature() {
    final PayloadAttestationMessageSchema schema =
        new PayloadAttestationMessageSchema(
            registry, "PayloadAttestationMessagePq", SszXmssSignatureSchema.INSTANCE);
    final XmssSignature signature = randomXmssSignature();
    final PayloadAttestationMessage message =
        schema.create(
            UInt64.valueOf(9), dataStructureUtil.randomPayloadAttestationData(), signature);

    final PayloadAttestationMessage decoded = schema.sszDeserialize(message.sszSerialize());

    assertThat(decoded).isEqualTo(message);
    assertThat(decoded.getValidatorIndex()).isEqualTo(UInt64.valueOf(9));
    assertThat(decoded.getXmssSignature()).isEqualTo(signature);
    assertThat(message.sszSerialize().size())
        .isEqualTo(
            8
                + dataStructureUtil.randomPayloadAttestationData().sszSerialize().size()
                + PqConstants.XMSS_SIGNATURE_SIZE);
    assertThatThrownBy(decoded::getSignature).isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(
            () ->
                schema.create(
                    UInt64.ONE,
                    dataStructureUtil.randomPayloadAttestationData(),
                    dataStructureUtil.randomSignature()))
        .isInstanceOf(IllegalStateException.class);

    final PayloadAttestationMessage blsMessage =
        dataStructureUtil.randomPayloadAttestationMessage();
    assertThat(blsMessage.isXmssSigned()).isFalse();
    assertThat(blsMessage.getSchema().sszDeserialize(blsMessage.sszSerialize()).getSignature())
        .isEqualTo(blsMessage.getSignature());
  }

  private XmssSignature randomXmssSignature() {
    return XmssSignature.fromBytes(dataStructureUtil.randomBytes(PqConstants.XMSS_SIGNATURE_SIZE));
  }
}
