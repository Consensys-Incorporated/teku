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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.spec.generator.signatures.NoOpLocalSigner.NO_OP_SIGNER;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.json.types.validator.AttesterDuties;
import tech.pegasys.teku.ethereum.json.types.validator.AttesterDuty;
import tech.pegasys.teku.ethereum.json.types.validator.PayloadTimelinessCommitteeDuties;
import tech.pegasys.teku.ethereum.json.types.validator.ProposerDuties;
import tech.pegasys.teku.ethereum.json.types.validator.ProposerDuty;
import tech.pegasys.teku.ethereum.json.types.validator.PtcDuty;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.async.StubAsyncRunner;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.logic.versions.pq.helpers.MiscHelpersPq;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.api.ValidatorTimingChannel;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;
import tech.pegasys.teku.xmss.XmssPublicKey;

class PqDutyKeysTest {

  private final DataStructureUtil dataStructureUtil =
      new DataStructureUtil(TestSpecFactory.createMinimalPq());
  private final ValidatorApiChannel validatorApiChannel = mock(ValidatorApiChannel.class);
  private final OwnedValidators validators = new OwnedValidators();

  // Index 3 is a PQ validator, index 4 a validator without PQ keys
  private final BLSPublicKey pqKey = dataStructureUtil.randomPublicKey();
  private final BLSPublicKey blsOnlyKey = dataStructureUtil.randomPublicKey();
  private final Bytes32 dependentRoot = dataStructureUtil.randomBytes32();
  private final XmssPublicKey xmssKey = dataStructureUtil.randomXmssPublicKey();
  private final BLSPublicKey otherDutyKey = dutyKey(dataStructureUtil.randomXmssPublicKey());

  private PqDutyKeys pqDutyKeys;

  @BeforeEach
  void setUp() {
    final XmssSigner xmssSigner = mock(XmssSigner.class);
    when(xmssSigner.getPublicKey()).thenReturn(xmssKey);
    validators.addValidator(
        new Validator(
            pqKey,
            NO_OP_SIGNER,
            Optional::empty,
            true,
            Optional.of(new PqValidatorKeys(xmssSigner, null))));
    validators.addValidator(new Validator(blsOnlyKey, NO_OP_SIGNER, Optional::empty));
    when(validatorApiChannel.getValidatorIndices(validators.getPublicKeys()))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(blsOnlyKey, 4))));
    when(validatorApiChannel.getValidatorIndicesByXmssKey(Set.of(xmssKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(xmssKey, 3))));
    final ValidatorIndexProvider validatorIndexProvider =
        new ValidatorIndexProvider(
            validators,
            validatorApiChannel,
            new StubAsyncRunner(),
            mock(ValidatorTimingChannel.class));
    validatorIndexProvider.lookupValidators();
    pqDutyKeys = new PqDutyKeys(validators, validatorIndexProvider);
  }

  @Test
  void namesOwnedPqValidatorsInAttesterDuties() {
    final AttesterDuties duties =
        new AttesterDuties(
            true,
            dependentRoot,
            List.of(
                attesterDuty(dutyKey(xmssKey), 3),
                attesterDuty(otherDutyKey, 4),
                attesterDuty(otherDutyKey, 5)));

    assertThat(pqDutyKeys.nameValidators(duties))
        .isEqualTo(
            new AttesterDuties(
                true,
                dependentRoot,
                List.of(
                    attesterDuty(pqKey, 3),
                    // Only validators with PQ keys are found by index
                    attesterDuty(otherDutyKey, 4),
                    attesterDuty(otherDutyKey, 5))));
  }

  @Test
  void namesOwnedPqValidatorsInDutiesWithTheAllZeroKey() {
    // An older beacon node names every PQ validator by 48 zero bytes
    final BLSPublicKey zeroKey = BLSPublicKey.fromBytesCompressed(Bytes48.ZERO);
    final AttesterDuties duties =
        new AttesterDuties(false, dependentRoot, List.of(attesterDuty(zeroKey, 3)));

    assertThat(pqDutyKeys.nameValidators(duties))
        .isEqualTo(new AttesterDuties(false, dependentRoot, List.of(attesterDuty(pqKey, 3))));
  }

  @Test
  void namesOwnedPqValidatorsInProposerDuties() {
    final UInt64 slot = UInt64.valueOf(9);
    final ProposerDuties duties =
        new ProposerDuties(
            dependentRoot,
            List.of(
                new ProposerDuty(dutyKey(xmssKey), 3, slot),
                new ProposerDuty(otherDutyKey, 6, slot.plus(1))),
            false);

    assertThat(pqDutyKeys.nameValidators(duties))
        .isEqualTo(
            new ProposerDuties(
                dependentRoot,
                List.of(
                    new ProposerDuty(pqKey, 3, slot),
                    new ProposerDuty(otherDutyKey, 6, slot.plus(1))),
                false));
  }

  @Test
  void namesOwnedPqValidatorsInPtcDuties() {
    final UInt64 slot = UInt64.valueOf(9);
    final PayloadTimelinessCommitteeDuties duties =
        new PayloadTimelinessCommitteeDuties(
            false, dependentRoot, List.of(new PtcDuty(dutyKey(xmssKey), UInt64.valueOf(3), slot)));

    assertThat(pqDutyKeys.nameValidators(duties))
        .isEqualTo(
            new PayloadTimelinessCommitteeDuties(
                false, dependentRoot, List.of(new PtcDuty(pqKey, UInt64.valueOf(3), slot))));
  }

  @Test
  void keepsDutiesThatNameAKey() {
    final AttesterDuties duties =
        new AttesterDuties(false, dependentRoot, List.of(attesterDuty(blsOnlyKey, 3)));

    assertThat(pqDutyKeys.nameValidators(duties)).isSameAs(duties);
  }

  private static BLSPublicKey dutyKey(final XmssPublicKey xmssPublicKey) {
    return BLSPublicKey.fromBytesCompressed(MiscHelpersPq.computeRequestPubkey(xmssPublicKey));
  }

  private AttesterDuty attesterDuty(final BLSPublicKey publicKey, final int validatorIndex) {
    return new AttesterDuty(publicKey, validatorIndex, 4, 0, 1, 2, UInt64.valueOf(9));
  }
}
