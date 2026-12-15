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

package tech.pegasys.teku.reference.pq;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.ethtests.finder.TestDefinition;
import tech.pegasys.teku.ethtests.finder.XmssTestFinder;
import tech.pegasys.teku.reference.TestDataUtils;
import tech.pegasys.teku.reference.TestExecutor;
import tech.pegasys.teku.xmss.Xmss;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssPublicKey;
import tech.pegasys.teku.xmss.XmssSignature;

/**
 * The {@code xmss/verify} general tests (consensus-specs tests/formats/xmss/verify.md): xmss_verify
 * of one public key, message and signature. A signature that does not decode to an {@code
 * XMSSSignature}, as one of the wrong length, does not verify.
 */
public class XmssVerifyTestExecutor implements TestExecutor {

  @Override
  public void runTest(final TestDefinition testDefinition) throws Throwable {
    final Data data =
        TestDataUtils.loadYaml(testDefinition, XmssTestFinder.XMSS_DATA_FILE, Data.class);
    final XmssPublicKey publicKey = XmssPublicKey.fromHexString(data.input.publicKey);
    final Bytes message = Bytes.fromHexString(data.input.message);
    final Bytes signature = Bytes.fromHexString(data.input.signature);

    final boolean verified =
        signature.size() == XmssConstants.SIGNATURE_SIZE
            && Xmss.verify(publicKey, message, XmssSignature.fromBytes(signature));

    assertThat(verified).isEqualTo(data.output);
  }

  private static class Data {
    @JsonProperty(value = "input", required = true)
    private Input input;

    @JsonProperty(value = "output", required = true)
    private boolean output;
  }

  private static class Input {
    @JsonProperty(value = "pubkey", required = true)
    private String publicKey;

    @JsonProperty(value = "message", required = true)
    private String message;

    @JsonProperty(value = "signature", required = true)
    private String signature;
  }
}
