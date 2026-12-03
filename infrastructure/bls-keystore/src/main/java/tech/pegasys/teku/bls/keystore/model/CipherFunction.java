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

package tech.pegasys.teku.bls.keystore.model;

import com.fasterxml.jackson.annotation.JsonValue;

public enum CipherFunction {
  /** EIP-2335: the key is the first 16 bytes of the decryption key, the checksum the next 16. */
  AES_128_CTR("aes-128-ctr", 16),
  /** ERC-8519: the key is the first 32 bytes of the decryption key, the checksum the next 32. */
  AES_256_CTR("aes-256-ctr", 32);

  private final String jsonValue;
  private final int keySize;

  CipherFunction(final String jsonValue, final int keySize) {
    this.jsonValue = jsonValue;
    this.keySize = keySize;
  }

  /**
   * The size of the cipher's key in bytes. The decryption key's next {@code keySize} bytes are
   * hashed into the checksum, so the decryption key must be at least twice as long.
   */
  public int getKeySize() {
    return keySize;
  }

  @JsonValue
  public String getJsonValue() {
    return this.jsonValue;
  }
}
