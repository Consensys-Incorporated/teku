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

import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.keystore.model.KeyStoreData;
import tech.pegasys.teku.ethereum.signingrecord.ValidatorSigningRecord;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.blocks.BeaconBlock;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.DeletableSigner;
import tech.pegasys.teku.spec.signatures.DeletableXmssSigner;
import tech.pegasys.teku.spec.signatures.LocalSlashingProtectorConcurrentAccess;
import tech.pegasys.teku.spec.signatures.Signer;
import tech.pegasys.teku.spec.signatures.SlashingProtectedXmssSigner;
import tech.pegasys.teku.spec.signatures.SlashingProtector;
import tech.pegasys.teku.spec.signatures.xmss.XmssSigner;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.client.restapi.apis.schema.PostKeyResult;

public class SlashingProtectedValidatorSourceTest {
  private final Spec spec = TestSpecFactory.createMinimalPhase0();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final ValidatorSource delegate = mock(ValidatorSource.class);
  private final Path baseDir = Path.of("/data");
  private final SyncDataAccessor dataWriter = mock(SyncDataAccessor.class);
  private final SlashingProtector slashingProtector =
      new LocalSlashingProtectorConcurrentAccess(dataWriter, baseDir);
  private final ValidatorSource validatorSource =
      new SlashingProtectedValidatorSource(delegate, slashingProtector);

  @Test
  void shouldDelegateCanAddValidator() {
    validatorSource.canUpdateValidators();
    verify(delegate).canUpdateValidators();
  }

  @Test
  void shouldDelegateDeleteValidator() {
    final BLSPublicKey publicKey = dataStructureUtil.randomPublicKey();
    validatorSource.deleteValidator(publicKey);
    verify(delegate).deleteValidator(publicKey);
  }

  @Test
  void availableValidators_shouldBeReadOnly() {
    final ValidatorSource.ValidatorProvider provider =
        mock(ValidatorSource.ValidatorProvider.class);
    when(provider.isReadOnly()).thenReturn(true);
    doReturn(List.of(provider)).when(delegate).getAvailableValidators();
    assertThat(validatorSource.getAvailableValidators().get(0).isReadOnly()).isTrue();
  }

  @Test
  void addValidatorWithSignerUrl_shouldWrapWithSlashingProtectedSigner() {
    final Signer signer = mock(Signer.class);
    final BLSPublicKey publicKey = dataStructureUtil.randomPublicKey();
    when(signer.signBlock(any(), any()))
        .thenReturn(SafeFuture.completedFuture(dataStructureUtil.randomSignature()));
    when(delegate.addValidator(publicKey, Optional.<URL>empty()))
        .thenReturn(new AddValidatorResult(PostKeyResult.success(), Optional.of(signer)));

    final AddValidatorResult result = validatorSource.addValidator(publicKey, Optional.empty());
    final Signer slashingSigner = result.getSigner().orElseThrow();
    final BeaconBlock block = dataStructureUtil.randomBeaconBlock(1234);
    final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
    assertThat(slashingSigner.signBlock(block, forkInfo)).isCompleted();
    assertThat(slashingSigner.signBlock(block, forkInfo)).isCompletedExceptionally();
  }

  @Test
  void addValidator_shouldDemonstrateSlashingProtectedSigner() {
    final KeyStoreData keyStoreData = mock(KeyStoreData.class);
    final Signer signer = mock(Signer.class);
    final BLSPublicKey publicKey = dataStructureUtil.randomPublicKey();
    when(signer.signBlock(any(), any()))
        .thenReturn(SafeFuture.completedFuture(dataStructureUtil.randomSignature()));
    when(keyStoreData.getPubkey()).thenReturn(publicKey.toSSZBytes());
    when(delegate.addValidator(any(), any(), any()))
        .thenReturn(new AddValidatorResult(PostKeyResult.success(), Optional.of(signer)));

    final AddValidatorResult result = validatorSource.addValidator(keyStoreData, "pass", publicKey);
    final Signer slashingSigner = result.getSigner().orElseThrow();
    final BeaconBlock block = dataStructureUtil.randomBeaconBlock(1234);
    final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
    assertThat(slashingSigner.signBlock(block, forkInfo)).isCompleted();
    assertThat(slashingSigner.signBlock(block, forkInfo)).isCompletedExceptionally();
  }

  @Test
  void availableValidators_shouldWrapXmssSignerWithSlashingProtection() {
    final ValidatorSource.ValidatorProvider provider =
        mock(ValidatorSource.ValidatorProvider.class);
    final XmssSigner xmssSigner = mock(XmssSigner.class);
    when(provider.createXmssSigner()).thenReturn(Optional.of(xmssSigner));
    doReturn(List.of(provider)).when(delegate).getAvailableValidators();

    assertThat(validatorSource.getAvailableValidators().get(0).createXmssSigner())
        .containsInstanceOf(SlashingProtectedXmssSigner.class);
  }

  @Test
  void availableValidators_xmssSignerShouldRefuseSurroundVote() {
    final ValidatorSource.ValidatorProvider provider =
        mock(ValidatorSource.ValidatorProvider.class);
    final XmssSigner xmssSigner = mock(XmssSigner.class);
    when(provider.getPublicKey()).thenReturn(dataStructureUtil.randomPublicKey());
    when(provider.createXmssSigner()).thenReturn(Optional.of(xmssSigner));
    when(xmssSigner.signAttestationData(any(), any())).thenReturn(new SafeFuture<>());
    doReturn(List.of(provider)).when(delegate).getAvailableValidators();

    final XmssSigner signer =
        validatorSource.getAvailableValidators().get(0).createXmssSigner().orElseThrow();
    final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
    final AttestationData surrounded = attestationData(5, 10);
    final AttestationData surrounding = attestationData(3, 11);

    assertThat(signer.signAttestationData(surrounded, forkInfo)).isNotCompleted();
    assertThat(signer.signAttestationData(surrounding, forkInfo)).isCompletedExceptionally();
    verify(xmssSigner).signAttestationData(surrounded, forkInfo);
    verify(xmssSigner, never()).signAttestationData(surrounding, forkInfo);
  }

  @Test
  void deletedXmssSigner_shouldNotOverwriteHistoryImportedBeforeReimport() throws Exception {
    final BLSPublicKey publicKey = dataStructureUtil.randomPublicKey();
    final ValidatorSource.ValidatorProvider provider =
        mock(ValidatorSource.ValidatorProvider.class);
    final XmssSigner xmssSigner = mock(XmssSigner.class);
    when(provider.getPublicKey()).thenReturn(publicKey);
    when(provider.createSigner()).thenReturn(mock(Signer.class));
    when(provider.createXmssSigner()).thenReturn(Optional.of(xmssSigner));
    when(xmssSigner.signAttestationData(any(), any())).thenReturn(SafeFuture.completedFuture(null));
    doReturn(List.of(provider)).when(delegate).getAvailableValidators();
    final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
    final Path recordPath =
        baseDir.resolve(publicKey.toBytesCompressed().toUnprefixedHexString() + ".yml");
    final AttestationData laterAttestation = attestationData(6, 11);

    final ValidatorSource.ValidatorProvider protectedProvider =
        validatorSource.getAvailableValidators().get(0);
    final XmssSigner signer =
        new DeletableXmssSigner(protectedProvider.createXmssSigner().orElseThrow());
    final Signer blsSigner = new DeletableSigner(protectedProvider.createSigner());
    assertThat(signer.signAttestationData(attestationData(5, 10), forkInfo)).isCompleted();
    // Validator removal deletes the XMSS signer, then the BLS signer, which evicts the record.
    signer.delete();
    blsSigner.delete();

    // While the key is removed, an import raises the record in storage.
    final ValidatorSigningRecord importedRecord =
        new ValidatorSigningRecord(
            Optional.of(forkInfo.getGenesisValidatorsRoot()),
            UInt64.valueOf(5000),
            UInt64.valueOf(905),
            UInt64.valueOf(906));
    when(dataWriter.read(recordPath)).thenReturn(Optional.of(importedRecord.toBytes()));

    assertThat(signer.signAttestationData(laterAttestation, forkInfo)).isCompletedExceptionally();
    final XmssSigner reimported =
        new DeletableXmssSigner(
            validatorSource.getAvailableValidators().get(0).createXmssSigner().orElseThrow());
    assertThat(reimported.signAttestationData(laterAttestation, forkInfo))
        .isCompletedExceptionally();
    verify(dataWriter, times(1)).syncedWrite(eq(recordPath), any());
    verify(xmssSigner, never()).signAttestationData(laterAttestation, forkInfo);
  }

  private AttestationData attestationData(final long sourceEpoch, final long targetEpoch) {
    final AttestationData data = dataStructureUtil.randomAttestationData();
    return new AttestationData(
        data.getSlot(),
        data.getIndex(),
        data.getBeaconBlockRoot(),
        dataStructureUtil.randomCheckpoint(UInt64.valueOf(sourceEpoch)),
        dataStructureUtil.randomCheckpoint(UInt64.valueOf(targetEpoch)));
  }
}
