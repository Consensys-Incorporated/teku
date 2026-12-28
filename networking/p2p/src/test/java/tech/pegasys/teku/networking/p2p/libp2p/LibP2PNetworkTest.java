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

package tech.pegasys.teku.networking.p2p.libp2p;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import io.libp2p.core.Host;
import io.libp2p.core.PeerId;
import io.libp2p.core.crypto.KeyKt;
import io.libp2p.core.crypto.KeyType;
import io.libp2p.core.crypto.PrivKey;
import java.util.List;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.networking.p2p.gossip.GossipNetwork;

class LibP2PNetworkTest {

  @Test
  void getPrivateKey_shouldReturnTheScalarOfSecp256k1Key() {
    final PrivKey privKey = KeyKt.generateKeyPair(KeyType.SECP256K1).component1();

    assertThat(createNetwork(privKey).getPrivateKey()).isEqualTo(Bytes.wrap(privKey.raw()));
  }

  @Test
  void getPrivateKey_shouldRejectEcdsaKey() {
    final LibP2PNetwork network = createNetwork(KeyKt.generateKeyPair(KeyType.ECDSA).component1());

    assertThatThrownBy(network::getPrivateKey)
        .isInstanceOf(InvalidConfigurationException.class)
        .hasMessageContaining("secp256k1")
        .hasMessageContaining("ECDSA");
  }

  private static LibP2PNetwork createNetwork(final PrivKey privKey) {
    return new LibP2PNetwork(
        privKey,
        new LibP2PNodeId(PeerId.fromPubKey(privKey.publicKey())),
        mock(Host.class),
        mock(PeerManager.class),
        List.of(),
        mock(GossipNetwork.class),
        List.of(),
        true,
        false);
  }
}
