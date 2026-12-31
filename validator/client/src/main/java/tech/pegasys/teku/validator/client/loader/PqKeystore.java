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

package tech.pegasys.teku.validator.client.loader;

import java.nio.file.Path;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * What a validator's ERC-8519 keystore names of its keys. The keys built from its seed must be
 * these.
 *
 * @param file the keystore's file
 * @param ranges the leaves and slots the keystore's keys are over
 * @param account the account of the keys' mnemonic whose first keys these are, which locates the
 *     leanXMSS key in the network's published caches. Empty if the keystore doesn't tell.
 */
public record PqKeystore(
    Path file,
    XmssPublicKey publicKey,
    Bytes vrfRoot,
    PqKeyRanges ranges,
    Optional<Long> account) {}
