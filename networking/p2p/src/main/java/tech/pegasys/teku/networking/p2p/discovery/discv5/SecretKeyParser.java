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

package tech.pegasys.teku.networking.p2p.discovery.discv5;

import crypto.pb.Crypto;
import io.libp2p.core.crypto.PrivKey;
import java.math.BigInteger;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.crypto.SECP256K1.SecretKey;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;

public class SecretKeyParser {

  /**
   * Returns the secp256k1 scalar of a libp2p private key. Discovery signs the node record with it
   * and derives the node id from it, so a key of any other type can't be used.
   *
   * @throws InvalidConfigurationException if the key is not a secp256k1 key
   */
  public static Bytes toDiscoveryPrivateKey(final PrivKey privKey) {
    if (privKey.getKeyType() != Crypto.KeyType.Secp256k1) {
      throw new InvalidConfigurationException(
          String.format(
              "The p2p private key is of type %s, but a secp256k1 key is needed to derive the "
                  + "discovery node id. Discovery requires it, and so does custody when p2p is "
                  + "disabled. Provide a secp256k1 key with --p2p-private-key-file, or remove the "
                  + "private key option to have Teku generate one.",
              privKey.getKeyType().name()));
    }
    return Bytes.wrap(privKey.raw());
  }

  public static SecretKey fromLibP2pPrivKey(final Bytes key) {
    return SecretKey.fromInteger(new BigInteger(key.toArrayUnsafe()));
  }
}
