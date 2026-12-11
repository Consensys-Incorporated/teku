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

package tech.pegasys.teku.storage.server;

/**
 * A storage component found, while writing, that the data already stored is inconsistent, and it
 * has confirmed this: for example a record that must exist is missing, or a stored value cannot be
 * decoded. Retrying the same update cannot succeed and could make the damage worse, so {@link
 * RetryingStorageUpdateChannel} does not retry it: it stops accepting updates and reports the
 * failure as fatal at once. The exception is always unrecoverable.
 *
 * <p>Throw it only for such a confirmed inconsistency in stored data found by a write. Never throw
 * it for an I/O or database error, such as a full disk or a failed RocksDB call, even when that
 * error is unrecoverable: those keep the usual retries. Use {@link
 * DatabaseStorageException#unrecoverable(String, Throwable)} for them.
 */
public class DatabaseInconsistencyException extends DatabaseStorageException {

  public DatabaseInconsistencyException(final String message) {
    super(message, true, null);
  }

  public DatabaseInconsistencyException(final String message, final Throwable cause) {
    super(message, true, cause);
  }
}
