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

import java.nio.file.FileSystemException;
import java.nio.file.Path;

/** A node has the database open: the lock on one of its {@code LOCK} files is taken. */
public class DatabaseInUseException extends FileSystemException {

  public DatabaseInUseException(final Path lockFile) {
    super(lockFile.toString(), null, "the database is in use");
  }
}
