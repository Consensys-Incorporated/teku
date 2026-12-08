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

import java.io.IOException;
import okio.BufferedSource;

/** Reads the start of a response body, e.g. an error message, without buffering all of it. */
public final class ResponseBodyPrefix {

  static final String TRUNCATED_MARKER = "…";

  private ResponseBodyPrefix() {}

  /**
   * Reads at most {@code maxBytes} of the body as UTF-8, ending with {@value #TRUNCATED_MARKER}
   * when there was more. Never cuts through a multi-byte character.
   */
  public static String readUtf8(final BufferedSource source, final long maxBytes)
      throws IOException {
    final boolean truncated = source.request(maxBytes + 1);
    if (!truncated) {
      return source.readUtf8(source.getBuffer().size());
    }
    long length = maxBytes;
    // 10xxxxxx bytes continue a character, so the cut must move back to the start of that character
    while (length > 0 && (source.getBuffer().getByte(length) & 0xC0) == 0x80) {
      length--;
    }
    return source.readUtf8(length) + TRUNCATED_MARKER;
  }
}
