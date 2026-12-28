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

import static tech.pegasys.teku.infrastructure.logging.StatusLogger.STATUS_LOG;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.infrastructure.exceptions.InvalidConfigurationException;
import tech.pegasys.teku.service.serviceutils.layout.DataDirLayout;
import tech.pegasys.teku.spec.signatures.DeletableSigner;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;
import tech.pegasys.teku.validator.api.GraffitiProvider;
import tech.pegasys.teku.validator.api.UpdatableGraffitiProvider;
import tech.pegasys.teku.validator.client.PqValidatorKeys;
import tech.pegasys.teku.validator.client.Validator;
import tech.pegasys.teku.validator.client.loader.ValidatorSource.ValidatorProvider;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * Loads validators in parallel while also limiting the number of keystores being decrypted
 * simultaneously. This is required because decrypting scrypt keystores uses a significant amount of
 * memory. If a simple `parallelStream` was used and the machine had a large number of CPUs the
 * available memory would be exhausted resulting in a crash with `OutOfMemoryError`.
 *
 * <p>Progress is reported to the logs to keep the user informed as loading a large number of keys
 * can be slow.
 */
public class MultithreadedValidatorLoader {

  /**
   * @param addEachOnceLoaded whether to add each validator to {@code ownedValidators} as soon as it
   *     has loaded, rather than all of them once every one has. If one then fails to load, those
   *     loaded before it have already been added.
   */
  public static void loadValidators(
      final OwnedValidators ownedValidators,
      final Map<BLSPublicKey, ValidatorProvider> providers,
      final GraffitiProvider defaultGraffitiProvider,
      final Function<BLSPublicKey, Optional<Bytes32>> updatableGraffitiProvider,
      final Optional<DataDirLayout> maybeDataDirLayout,
      final Optional<PqKeyFactory> pqKeyFactory,
      final boolean addEachOnceLoaded) {
    final int totalValidatorCount = providers.size();
    STATUS_LOG.loadingValidators(totalValidatorCount);

    final ExecutorService executorService =
        Executors.newFixedThreadPool(Math.min(4, Runtime.getRuntime().availableProcessors()));
    try {
      final AtomicInteger numberOfLoadedKeys = new AtomicInteger(0);
      final List<Future<Validator>> futures =
          providers.values().stream()
              .map(
                  provider ->
                      executorService.submit(
                          () -> {
                            final BLSPublicKey publicKey = provider.getPublicKey();
                            final GraffitiProvider graffitiProvider =
                                maybeDataDirLayout
                                    .<GraffitiProvider>map(
                                        dataDirLayout ->
                                            new UpdatableGraffitiProvider(
                                                () -> updatableGraffitiProvider.apply(publicKey),
                                                defaultGraffitiProvider))
                                    .orElse(defaultGraffitiProvider);
                            final Optional<Bytes> keystoreXmssKey = provider.getXmssPublicKey();
                            if (keystoreXmssKey.isPresent() && pqKeyFactory.isEmpty()) {
                              throw new InvalidConfigurationException(
                                  "PQ validator "
                                      + keystoreXmssKey.get()
                                      + " has an ERC-8519 keystore, which holds no BLS key:"
                                      + " it can only validate on a network with the PQ fork");
                            }
                            final Signer signer = provider.createSigner();
                            // Only after createSigner: the provider has the seeds once it has
                            // decrypted its keystore
                            final Optional<PqValidatorKeys> pqKeys =
                                pqKeyFactory.flatMap(
                                    factory ->
                                        provider
                                            .getPqSeeds()
                                            .map(
                                                seeds ->
                                                    factory.create(
                                                        publicKey, seeds, publishedKey(provider))));
                            keystoreXmssKey.ifPresent(
                                expected ->
                                    checkXmssKey(
                                        expected,
                                        pqKeys.orElseThrow(),
                                        pqKeyFactory.orElseThrow().getRanges()));
                            final Validator validator =
                                new Validator(
                                    publicKey,
                                    new DeletableSigner(signer),
                                    graffitiProvider,
                                    provider.isReadOnly(),
                                    pqKeys);
                            if (addEachOnceLoaded) {
                              ownedValidators.addValidator(validator);
                            }
                            int loadedValidatorCount = numberOfLoadedKeys.incrementAndGet();
                            if (loadedValidatorCount % 10 == 0) {
                              STATUS_LOG.atLoadedValidatorNumber(
                                  loadedValidatorCount, totalValidatorCount);
                            }
                            return validator;
                          }))
              .toList();

      final List<Validator> addedValidators = new ArrayList<>();
      for (Future<Validator> future : futures) {
        final Validator validator = future.get();
        addedValidators.add(validator);
      }

      if (!addEachOnceLoaded) {
        // Only start adding validators once we've successfully loaded all keys
        addedValidators.forEach(ownedValidators::addValidator);
      }

      pqKeyFactory.ifPresent(PqKeyFactory::logXmssKeySources);
      STATUS_LOG.validatorsInitialised(
          addedValidators.stream()
              .map(validator -> validator.getPublicKey().toAbbreviatedString())
              .toList());
    } catch (InterruptedException e) {
      throw new RuntimeException("Interrupted while attempting to load validator key files", e);
    } catch (ExecutionException e) {
      if (e.getCause() instanceof RuntimeException) {
        throw (RuntimeException) e.getCause();
      }
      throw new RuntimeException("Unable to load validator key files", e);
    } finally {
      executorService.shutdownNow();
    }
  }

  // The account and key an ERC-8519 keystore names, to find the key in the published caches
  private static Optional<PqKeyFactory.PublishedKey> publishedKey(
      final ValidatorProvider provider) {
    return provider
        .getPqAccount()
        .flatMap(
            account ->
                provider
                    .getXmssPublicKey()
                    .filter(key -> key.size() == XmssConstants.PUBLIC_KEY_SIZE)
                    .map(
                        key ->
                            new PqKeyFactory.PublishedKey(account, XmssPublicKey.fromBytes(key))));
  }

  /**
   * An ERC-8519 keystore names its XMSS key, and leaves out over which leaves it was built: the key
   * Teku signs with is over the network's leaves ({@code --xmss-leaves}), so it must be the
   * keystore's.
   */
  private static void checkXmssKey(
      final Bytes expected, final PqValidatorKeys pqKeys, final PqKeyRanges ranges) {
    final Bytes built = pqKeys.xmssSigner().getPublicKey().toBytes();
    if (!built.equals(expected)) {
      throw new InvalidConfigurationException(
          String.format(
              "The ERC-8519 keystore of PQ validator %s holds the seed of XMSS key %s over the"
                  + " leaves %s, which Teku signs with. Set --xmss-leaves to the leaves the"
                  + " network's keys were generated over (eth2-val-tools pq-keys --xmss-leaves),"
                  + " and --vrf-slots to their VRF slots",
              expected, built, ranges.xmssLeaves()));
    }
  }
}
