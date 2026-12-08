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

package tech.pegasys.teku.infrastructure.http;

import static org.assertj.core.api.Assertions.assertThat;
import static tech.pegasys.teku.infrastructure.http.ResponseBodyPrefix.TRUNCATED_MARKER;

import java.io.IOException;
import okio.Buffer;
import org.junit.jupiter.api.Test;

class ResponseBodyPrefixTest {

  @Test
  void readsWholeBodyWithinLimit() throws IOException {
    assertThat(read("bad request", 11)).isEqualTo("bad request");
    assertThat(read("bad request", 100)).isEqualTo("bad request");
  }

  @Test
  void marksBodyCutAtLimit() throws IOException {
    assertThat(read("bad request", 3)).isEqualTo("bad" + TRUNCATED_MARKER);
  }

  @Test
  void doesNotCutThroughMultiByteCharacter() throws IOException {
    // "é" is 2 bytes and "€" is 3 bytes in UTF-8, so a 2 byte limit falls inside "€"
    assertThat(read("€uro", 2)).isEqualTo(TRUNCATED_MARKER);
    assertThat(read("é€", 4)).isEqualTo("é" + TRUNCATED_MARKER);
    assertThat(read("é€", 5)).isEqualTo("é€");
  }

  private static String read(final String body, final long maxBytes) throws IOException {
    return ResponseBodyPrefix.readUtf8(new Buffer().writeUtf8(body), maxBytes);
  }
}
