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

package tech.pegasys.teku.infrastructure.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Known answers for {@link Hash#shake256(Bytes, int)}. The 40-byte outputs are those of the PQ
 * spec's shake256, read from the executable spec at consensus-specs pq-orbit eda0e51e; the other
 * lengths are Python's hashlib.shake_256.
 */
class HashShake256Test {

  private static final Bytes ABC = Bytes.fromHexString("0x616263");

  @ParameterizedTest(name = "{0}")
  @CsvSource({
    "empty, 0x, 0x46b9dd2b0ba88d13233b3feb743eeb243fcd52ea62b81b82b50c27646ed5762fd75dc4ddd8c0f200",
    "abc, 0x616263, 0x483366601360a8771c6863080cc4114d8db44530f8f1e1ee4f94ea37e78b5739d5a15bef186a5386",
    // compute_legacy_xmss_pubkey of the BLS key 0x00..2f: the key, then LEGACY_XMSS_PUBKEY_DOMAIN
    "legacy key,"
        + " 0x000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
        + "202122232425262728292a2b2c2d2e2f00,"
        + " 0x9ef877fddbe8891c6e4e79eaf022e563defaca6b152161b9a423e8fe96a403e774b2d352cf74c934"
  })
  void shouldMatchTheSpecsShake256(final String name, final String input, final String output) {
    assertThat(Hash.shake256(Bytes.fromHexString(input), 40))
        .isEqualTo(Bytes.fromHexString(output));
  }

  @Test
  void shouldAbsorbAnInputLongerThanOneBlock() {
    // Bytes 0 to 199: more than SHAKE256's 136-byte rate
    final byte[] input = new byte[200];
    for (int i = 0; i < input.length; i++) {
      input[i] = (byte) i;
    }
    assertThat(Hash.shake256(Bytes.wrap(input), 40))
        .isEqualTo(
            Bytes.fromHexString(
                "0x4ee1ca03272b05d3bfb1e1c79a967f823b9fc5e4bb3987b1ba9e9cb5afb07a5ee3a07fbd457a9436"));
  }

  @Test
  void shouldGiveOtherOutputLengths() {
    // NIST's SHAKE256 value for the empty input, 512 bits
    assertThat(Hash.shake256(Bytes.EMPTY, 64))
        .isEqualTo(
            Bytes.fromHexString(
                "0x46b9dd2b0ba88d13233b3feb743eeb243fcd52ea62b81b82b50c27646ed5762f"
                    + "d75dc4ddd8c0f200cb05019d67b592f6fc821c49479ab48640292eacb3b7c4be"));
    assertThat(Hash.shake256(ABC, 32))
        .isEqualTo(
            Bytes.fromHexString(
                "0x483366601360a8771c6863080cc4114d8db44530f8f1e1ee4f94ea37e78b5739"));
  }

  @Test
  void shouldSqueezeMoreThanOneBlock() {
    // 300 bytes, more than the 136 bytes squeezed at a time
    assertThat(Hash.shake256(ABC, 300))
        .isEqualTo(
            Bytes.fromHexString(
                "0x483366601360a8771c6863080cc4114d8db44530f8f1e1ee4f94ea37e78b5739"
                    + "d5a15bef186a5386c75744c0527e1faa9f8726e462a12a4feb06bd8801e751e4"
                    + "1385141204f329979fd3047a13c5657724ada64d2470157b3cdc288620944d78"
                    + "dbcddbd912993f0913f164fb2ce95131a2d09a3e6d51cbfc622720d7a75c6334"
                    + "e8a2d7ec71a7cc29cf0ea610eeff1a588290a53000faa79932becec0bd3cd0b3"
                    + "3a7e5d397fed1ada9442b99903f4dcfd8559ed3950faf40fe6f3b5d710ed3b67"
                    + "7513771af6bfe11934817e8762d9896ba579d88d84ba7aa3cdc7055f6796f195"
                    + "bd9ae788f2f5bb96100d6bbaff7fbc6eea24d4449a2477d172a5507dcc931412"
                    + "fc346b1bb39b878330e026b12ddf384af3334560ea1d363966caa7d8ddcbec7d"
                    + "a52b42215c11d5f8ee57f341"));
  }

  @Test
  void shorterOutputShouldBeAPrefixOfALongerOne() {
    final Bytes longer = Hash.shake256(ABC, 300);
    for (final int length : new int[] {1, 36, 136, 137}) {
      assertThat(Hash.shake256(ABC, length)).isEqualTo(longer.slice(0, length));
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1})
  void shouldRejectAnOutputLengthThatIsNotPositive(final int outputLength) {
    assertThatThrownBy(() -> Hash.shake256(ABC, outputLength))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
