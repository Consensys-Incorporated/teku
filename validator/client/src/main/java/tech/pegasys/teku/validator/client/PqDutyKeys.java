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

package tech.pegasys.teku.validator.client;

import static tech.pegasys.teku.spec.logic.versions.pq.helpers.PredicatesPq.isLegacyPubkey;

import java.util.List;
import java.util.function.Function;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.json.types.validator.AttesterDuties;
import tech.pegasys.teku.ethereum.json.types.validator.AttesterDuty;
import tech.pegasys.teku.ethereum.json.types.validator.PayloadTimelinessCommitteeDuties;
import tech.pegasys.teku.ethereum.json.types.validator.ProposerDuties;
import tech.pegasys.teku.ethereum.json.types.validator.ProposerDuty;
import tech.pegasys.teku.ethereum.json.types.validator.PtcDuty;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;

/**
 * Names owned PQ validators in duties by their BLS keys. A PQ state holds no BLS keys, so a duty
 * from one names the validator's XMSS key in 48 bytes, {@code XMSS_DEPOSIT_PREFIX} and the key, and
 * this client finds the validator by the duty's index. Duties that name a BLS key are returned as
 * they are.
 */
public class PqDutyKeys {

  private final OwnedValidators ownedValidators;
  private final ValidatorIndexProvider validatorIndexProvider;

  public PqDutyKeys(
      final OwnedValidators ownedValidators, final ValidatorIndexProvider validatorIndexProvider) {
    this.ownedValidators = ownedValidators;
    this.validatorIndexProvider = validatorIndexProvider;
  }

  public AttesterDuties nameValidators(final AttesterDuties duties) {
    if (duties.getDuties().stream().noneMatch(duty -> isPq(duty.getPublicKey()))) {
      return duties;
    }
    return new AttesterDuties(
        duties.isExecutionOptimistic(),
        duties.getDependentRoot(),
        rename(
            duties.getDuties(),
            AttesterDuty::getPublicKey,
            AttesterDuty::getValidatorIndex,
            (duty, publicKey) ->
                new AttesterDuty(
                    publicKey,
                    duty.getValidatorIndex(),
                    duty.getCommitteeLength(),
                    duty.getCommitteeIndex(),
                    duty.getCommitteesAtSlot(),
                    duty.getValidatorCommitteeIndex(),
                    duty.getSlot())));
  }

  public ProposerDuties nameValidators(final ProposerDuties duties) {
    if (duties.getDuties().stream().noneMatch(duty -> isPq(duty.getPublicKey()))) {
      return duties;
    }
    return new ProposerDuties(
        duties.getDependentRoot(),
        rename(
            duties.getDuties(),
            ProposerDuty::getPublicKey,
            ProposerDuty::getValidatorIndex,
            (duty, publicKey) ->
                new ProposerDuty(publicKey, duty.getValidatorIndex(), duty.getSlot())),
        duties.isExecutionOptimistic());
  }

  public PayloadTimelinessCommitteeDuties nameValidators(
      final PayloadTimelinessCommitteeDuties duties) {
    if (duties.duties().stream().noneMatch(duty -> isPq(duty.publicKey()))) {
      return duties;
    }
    return new PayloadTimelinessCommitteeDuties(
        duties.executionOptimistic(),
        duties.dependentRoot(),
        rename(
            duties.duties(),
            PtcDuty::publicKey,
            duty -> duty.validatorIndex().intValue(),
            (duty, publicKey) -> new PtcDuty(publicKey, duty.validatorIndex(), duty.slot())));
  }

  private <T> List<T> rename(
      final List<T> duties,
      final Function<T, BLSPublicKey> publicKeyOf,
      final Function<T, Integer> validatorIndexOf,
      final Renamer<T> renamer) {
    return duties.stream()
        .map(
            duty -> {
              if (!isPq(publicKeyOf.apply(duty))) {
                return duty;
              }
              return validatorIndexProvider
                  .getXmssValidatorPublicKey(validatorIndexOf.apply(duty))
                  .filter(this::hasPqKeys)
                  .map(publicKey -> renamer.rename(duty, publicKey))
                  .orElse(duty);
            })
        .toList();
  }

  private boolean hasPqKeys(final BLSPublicKey publicKey) {
    return ownedValidators.getValidator(publicKey).flatMap(Validator::getPqKeys).isPresent();
  }

  private static boolean isPq(final BLSPublicKey publicKey) {
    return !isLegacyPubkey(publicKey.toBytesCompressed());
  }

  @FunctionalInterface
  private interface Renamer<T> {
    T rename(T duty, BLSPublicKey publicKey);
  }
}
