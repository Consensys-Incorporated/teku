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

package tech.pegasys.teku.spec.executionlayer;

import static tech.pegasys.teku.spec.config.SpecConfig.FAR_FUTURE_EPOCH;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.apache.tuweni.bytes.Bytes;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.bytes.Bytes20;
import tech.pegasys.teku.infrastructure.ssz.SszList;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.SpecVersion;
import tech.pegasys.teku.spec.config.SpecConfigHeze;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequest;
import tech.pegasys.teku.spec.datastructures.execution.versions.heze.ValidatorPqRegistrationRequestSchema;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.BeaconState;
import tech.pegasys.teku.spec.datastructures.state.beaconstate.versions.heze.BeaconStateHeze;
import tech.pegasys.teku.spec.schemas.SchemaDefinitionsHeze;
import tech.pegasys.teku.spec.signatures.xmss.PqDerivedKeys;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;

/**
 * The validator PQ registration requests (EIP-8483) of the execution layer stub's Heze payloads:
 * each mock validator not yet registered for itself registers the XMSS key and VRF root that Teku's
 * validator client derives from its BLS secret key, from its withdrawal address.
 */
public class StubPqRegistrations {

  private final Spec spec;
  private final PqKeyRanges pqKeyRanges;
  // The PQ data of each validator by index, empty for one that is not a mock validator
  private final Map<Integer, Optional<Bytes>> pqDataByIndex = new ConcurrentHashMap<>();

  public StubPqRegistrations(final Spec spec, final PqKeyRanges pqKeyRanges) {
    this.spec = spec;
    this.pqKeyRanges = pqKeyRanges;
  }

  public List<ValidatorPqRegistrationRequest> getRequests(final BeaconState state) {
    final SpecVersion specVersion = spec.atSlot(state.getSlot());
    final SszList<Validator> validators = state.getValidators();
    final Set<Integer> registered =
        BeaconStateHeze.required(state).getValidatorPqRegistrations().stream()
            .filter(
                registration ->
                    registration.getTargetIndex().equals(registration.getValidatorIndex()))
            .map(registration -> registration.getValidatorIndex().intValue())
            .collect(Collectors.toSet());
    final List<Integer> unregistered =
        IntStream.range(0, validators.size())
            .filter(index -> !registered.contains(index))
            .filter(
                index -> {
                  final Validator validator = validators.get(index);
                  return validator.getExitEpoch().equals(FAR_FUTURE_EPOCH)
                      && specVersion.predicates().hasExecutionWithdrawalCredential(validator);
                })
            .limit(
                SpecConfigHeze.required(specVersion.getConfig())
                    .getMaxValidatorPqRegistrationRequestsPerPayload())
            .boxed()
            .toList();
    // A key takes a while to build, so they are built in parallel
    unregistered.parallelStream()
        .forEach(
            index ->
                pqDataByIndex.computeIfAbsent(
                    index, __ -> derivePqData(index, validators.get(index).getPublicKey())));

    final ValidatorPqRegistrationRequestSchema schema =
        SchemaDefinitionsHeze.required(specVersion.getSchemaDefinitions())
            .getValidatorPqRegistrationRequestSchema();
    return unregistered.stream()
        .flatMap(
            index ->
                pqDataByIndex.get(index).stream()
                    .map(
                        pqData -> {
                          final Validator validator = validators.get(index);
                          return schema.create(
                              new Bytes20(validator.getWithdrawalCredentials().slice(12)),
                              validator.getPublicKey(),
                              pqData,
                              0);
                        }))
        .toList();
  }

  private Optional<Bytes> derivePqData(final int index, final BLSPublicKey publicKey) {
    final BLSKeyPair keyPair =
        new MockStartValidatorKeyPairFactory().generateKeyPairs(index, index + 1).getFirst();
    if (!keyPair.getPublicKey().equals(publicKey)) {
      return Optional.empty();
    }
    final PqValidatorSeeds seeds =
        PqValidatorSeeds.deriveFromBlsSecretKey(keyPair.getSecretKey().toBytes());
    return Optional.of(
        Bytes.concatenate(
            PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), pqKeyRanges).toBytes(),
            PqDerivedKeys.vrfRoot(seeds.vrfSeed(), pqKeyRanges)));
  }
}
