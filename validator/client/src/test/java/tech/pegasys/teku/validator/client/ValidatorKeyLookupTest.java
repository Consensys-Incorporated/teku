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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.assertThatSafeFuture;

import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.apache.tuweni.bytes.Bytes32;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.ethereum.json.types.beacon.StateValidatorData;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.api.ValidatorApiChannel;
import tech.pegasys.teku.validator.client.loader.OwnedValidators;
import tech.pegasys.teku.xmss.XmssPublicKey;

class ValidatorKeyLookupTest {
  private final Spec spec = TestSpecFactory.createDefault();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ValidatorApiChannel validatorApiChannel = mock(ValidatorApiChannel.class);
  private final OwnedValidators validators = new OwnedValidators();
  private final ValidatorKeyLookup lookup =
      new ValidatorKeyLookup(validatorApiChannel, validators::getValidator);

  private final BLSPublicKey blsOnlyKey = dataStructureUtil.randomPublicKey();
  private final BLSPublicKey pqKey = dataStructureUtil.randomPublicKey();
  private final Bytes32 xmssKey = dataStructureUtil.randomBytes32();

  @Test
  void shouldLookUpByBlsKeyWhenNoValidatorHasAnXmssSigner() {
    addBlsOnlyValidator();
    when(validatorApiChannel.getValidatorIndices(Set.of(blsOnlyKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(blsOnlyKey, 1))));

    assertThat(lookup.getValidatorIndices(Set.of(blsOnlyKey)))
        .isCompletedWithValue(Optional.of(Map.of(blsOnlyKey, 1)));
    verify(validatorApiChannel, never()).getValidatorIndicesByXmssKey(any());
  }

  @Test
  void shouldNotLookUpByBlsKeyWhenEveryValidatorIsFoundByXmssKey() {
    addPqValidator();
    when(validatorApiChannel.getValidatorIndicesByXmssKey(Set.of(xmssKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(xmssKey, 7))));

    assertThat(lookup.getValidatorIndices(Set.of(pqKey)))
        .isCompletedWithValue(Optional.of(Map.of(pqKey, 7)));
    verify(validatorApiChannel, never()).getValidatorIndices(any());
  }

  @Test
  void shouldLookUpValidatorsNotFoundByXmssKeyByBlsKey() {
    addBlsOnlyValidator();
    addPqValidator();
    when(validatorApiChannel.getValidatorIndicesByXmssKey(Set.of(xmssKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(xmssKey, 7))));
    when(validatorApiChannel.getValidatorIndices(Set.of(blsOnlyKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(blsOnlyKey, 1))));

    assertThat(lookup.getValidatorIndices(Set.of(blsOnlyKey, pqKey)))
        .isCompletedWithValue(Optional.of(Map.of(blsOnlyKey, 1, pqKey, 7)));
  }

  @Test
  void shouldKeepValidatorsFoundByXmssKeyWhenBlsKeysAreRejected() {
    // Lighthouse rejects BLS keys at PQ with a 400
    addBlsOnlyValidator();
    addPqValidator();
    when(validatorApiChannel.getValidatorIndicesByXmssKey(Set.of(xmssKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(xmssKey, 7))));
    when(validatorApiChannel.getValidatorIndices(Set.of(blsOnlyKey)))
        .thenReturn(SafeFuture.failedFuture(new IllegalArgumentException("Invalid params")));

    assertThat(lookup.getValidatorIndices(Set.of(blsOnlyKey, pqKey)))
        .isCompletedWithValue(Optional.of(Map.of(pqKey, 7)));
  }

  @Test
  void shouldLookUpByBlsKeyWhenXmssKeysAreRejected() {
    // Before PQ the state holds BLS keys, and a beacon node may reject XMSS keys
    addPqValidator();
    when(validatorApiChannel.getValidatorIndicesByXmssKey(Set.of(xmssKey)))
        .thenReturn(SafeFuture.failedFuture(new IllegalArgumentException("Invalid params")));
    when(validatorApiChannel.getValidatorIndices(Set.of(pqKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(pqKey, 3))));

    assertThat(lookup.getValidatorIndices(Set.of(pqKey)))
        .isCompletedWithValue(Optional.of(Map.of(pqKey, 3)));
  }

  @Test
  void shouldFailWhenBothLookupsFail() {
    addPqValidator();
    when(validatorApiChannel.getValidatorIndicesByXmssKey(Set.of(xmssKey)))
        .thenReturn(SafeFuture.failedFuture(new IOException("Server not available")));
    when(validatorApiChannel.getValidatorIndices(Set.of(pqKey)))
        .thenReturn(SafeFuture.failedFuture(new IOException("Server not available")));

    assertThatSafeFuture(lookup.getValidatorIndices(Set.of(pqKey)))
        .isCompletedExceptionallyWith(IOException.class);
  }

  @Test
  void shouldReturnNoDataWhenNeitherLookupHasData() {
    addPqValidator();
    when(validatorApiChannel.getValidatorIndicesByXmssKey(Set.of(xmssKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));
    when(validatorApiChannel.getValidatorIndices(Set.of(pqKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.empty()));

    assertThat(lookup.getValidatorIndices(Set.of(pqKey))).isCompletedWithValue(Optional.empty());
  }

  @Test
  void shouldLookUpStatusesByXmssKey() {
    addBlsOnlyValidator();
    addPqValidator();
    final StateValidatorData pqData = mock(StateValidatorData.class);
    final StateValidatorData blsData = mock(StateValidatorData.class);
    when(validatorApiChannel.getValidatorStatusesByXmssKey(Set.of(xmssKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(xmssKey, pqData))));
    when(validatorApiChannel.getValidatorStatuses(Set.of(blsOnlyKey)))
        .thenReturn(SafeFuture.completedFuture(Optional.of(Map.of(blsOnlyKey, blsData))));

    assertThat(lookup.getValidatorStatuses(Set.of(blsOnlyKey, pqKey)))
        .isCompletedWithValue(Optional.of(Map.of(blsOnlyKey, blsData, pqKey, pqData)));
  }

  private void addBlsOnlyValidator() {
    validators.addValidator(new Validator(blsOnlyKey, mock(Signer.class), Optional::empty));
  }

  private void addPqValidator() {
    final XmssSigner xmssSigner = mock(XmssSigner.class);
    when(xmssSigner.getPublicKey()).thenReturn(XmssPublicKey.fromBytes(xmssKey));
    validators.addValidator(
        new Validator(pqKey, mock(Signer.class), Optional::empty, false, Optional.of(xmssSigner)));
  }
}
