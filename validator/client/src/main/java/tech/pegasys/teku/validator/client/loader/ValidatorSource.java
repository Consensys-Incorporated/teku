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

import java.net.URL;
import java.util.List;
import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.keystore.model.KeyStoreData;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.validator.client.restapi.apis.schema.DeleteKeyResult;

public interface ValidatorSource {
  List<? extends ValidatorProvider> getAvailableValidators();

  boolean canUpdateValidators();

  DeleteKeyResult deleteValidator(BLSPublicKey publicKey);

  AddValidatorResult addValidator(
      KeyStoreData keyStoreData, String password, BLSPublicKey publicKey);

  AddValidatorResult addValidator(final BLSPublicKey publicKey, Optional<URL> signerUrl);

  interface ValidatorProvider {
    BLSPublicKey getPublicKey();

    Signer createSigner();

    boolean isReadOnly();

    /**
     * The PQ seeds derived from the validator's BLS secret key ({@link
     * PqValidatorSeeds#deriveFromBlsSecretKey}), once {@link #createSigner()} has loaded it. Empty
     * for a validator whose BLS key is held elsewhere, such as by an external signer.
     */
    default Optional<PqValidatorSeeds> getPqSeeds() {
      return Optional.empty();
    }

    /**
     * The XMSS public key the validator's keystore names, which the key built from {@link
     * #getPqSeeds()} must be. Present for a validator loaded from an ERC-8519 keystore, which has
     * no BLS key.
     */
    default Optional<Bytes> getXmssPublicKey() {
      return Optional.empty();
    }

    /**
     * The ERC-8517 account of the validator's keys, which locates its key in the network's
     * published key caches. Present for a validator loaded from an ERC-8519 keystore with a
     * validator account path.
     */
    default Optional<Long> getPqAccount() {
      return Optional.empty();
    }
  }
}
