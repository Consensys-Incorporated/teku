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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static tech.pegasys.teku.infrastructure.async.SafeFutureAssert.safeJoin;
import static tech.pegasys.teku.infrastructure.async.SyncAsyncRunner.SYNC_RUNNER;

import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.tuweni.bytes.Bytes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tech.pegasys.teku.bls.BLSKeyPair;
import tech.pegasys.teku.bls.BLSPublicKey;
import tech.pegasys.teku.bls.keystore.pq.PqValidatorSeeds;
import tech.pegasys.teku.infrastructure.async.SafeFuture;
import tech.pegasys.teku.infrastructure.io.SyncDataAccessor;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.Spec;
import tech.pegasys.teku.spec.TestSpecFactory;
import tech.pegasys.teku.spec.datastructures.interop.MockStartValidatorKeyPairFactory;
import tech.pegasys.teku.spec.datastructures.operations.AttestationData;
import tech.pegasys.teku.spec.datastructures.state.ForkInfo;
import tech.pegasys.teku.spec.signatures.SigningRootUtil;
import tech.pegasys.teku.spec.signatures.SlashingProtector;
import tech.pegasys.teku.spec.signatures.xmss.LocalXmssLeafCounters;
import tech.pegasys.teku.spec.signatures.xmss.PqDerivedKeys;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRange;
import tech.pegasys.teku.spec.signatures.xmss.PqKeyRanges;
import tech.pegasys.teku.spec.util.DataStructureUtil;
import tech.pegasys.teku.validator.client.PqValidatorKeys;
import tech.pegasys.teku.xmss.Vrf;
import tech.pegasys.teku.xmss.XmssSignature;
import tech.pegasys.teku.xmss.XmssSignatureVerifier;

/** A validator's PQ keys come from its BLS key, as the devnet's genesis derives them. */
class PqKeyFactoryTest {
  private final Spec spec = TestSpecFactory.createMinimalPq();
  private final DataStructureUtil dataStructureUtil = new DataStructureUtil(spec);
  private final BLSKeyPair blsKeyPair =
      new MockStartValidatorKeyPairFactory().generateKeyPairs(0, 1).getFirst();
  private final BLSPublicKey blsPublicKey = blsKeyPair.getPublicKey();
  private final PqValidatorSeeds seeds =
      PqValidatorSeeds.deriveFromBlsSecretKey(blsKeyPair.getSecretKey().toBytes());
  private final SlashingProtector slashingProtector = mock(SlashingProtector.class);

  @TempDir Path slashingProtectionDir;
  @TempDir Path cacheDir;

  @Test
  void givesKeysWhosePublicValuesGenesisRegistersAndThatSign() {
    when(slashingProtector.maySignAttestation(any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(true));
    final PqValidatorKeys keys = factory().create(blsPublicKey, seeds);

    assertThat(keys.xmssSigner().getPublicKey())
        .isEqualTo(PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), PqKeyRanges.DEFAULT));
    final Bytes vrfRoot = PqDerivedKeys.vrfRoot(seeds.vrfSeed(), PqKeyRanges.DEFAULT);
    assertThat(keys.vrfTree().getRoot()).isEqualTo(vrfRoot);
    assertThat(Vrf.verify(vrfRoot, UInt64.valueOf(9), keys.computeVrfProof(UInt64.valueOf(9))))
        .isTrue();

    final AttestationData data = dataStructureUtil.randomAttestationData(UInt64.ONE);
    final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
    final XmssSignature signature = safeJoin(keys.xmssSigner().signAttestationData(data, forkInfo));
    // Leaf 0 belongs to the key's registration
    assertThat(signature.getLeafIndex()).isEqualTo(UInt64.ONE);
    assertThat(
            XmssSignatureVerifier.LEAN_XMSS.verify(
                keys.xmssSigner().getPublicKey(),
                new SigningRootUtil(spec).signingRootForSignAttestationData(data, forkInfo),
                signature))
        .isTrue();
  }

  @Test
  void loadsTheXmssKeyFromItsCacheOnLaterStarts() throws Exception {
    final PqValidatorKeys first = factory().create(blsPublicKey, seeds);
    final Path cache = cacheFile();
    assertThat(cache).exists();

    final PqValidatorKeys second = factory().create(blsPublicKey, seeds);

    assertThat(second.xmssSigner().getPublicKey()).isEqualTo(first.xmssSigner().getPublicKey());
    assertThat(Files.readAllBytes(cache)).hasSizeGreaterThan(36);
  }

  @Test
  void rebuildsTheXmssKeyWhenItsCacheIsOfAnotherKey() throws Exception {
    final PqValidatorKeys first = factory().create(blsPublicKey, seeds);
    final Bytes cache = Bytes.wrap(Files.readAllBytes(cacheFile()));
    // Another seed's key cannot load from this cache
    final PqValidatorSeeds otherSeeds =
        PqValidatorSeeds.deriveFromBlsSecretKey(dataStructureUtil.randomBytes32());

    final PqValidatorKeys other = factory().create(blsPublicKey, otherSeeds);

    assertThat(other.xmssSigner().getPublicKey())
        .isEqualTo(PqDerivedKeys.xmssPublicKey(otherSeeds.xmssSeed(), PqKeyRanges.DEFAULT))
        .isNotEqualTo(first.xmssSigner().getPublicKey());
    assertThat(Bytes.wrap(Files.readAllBytes(cacheFile()))).isNotEqualTo(cache);
  }

  @Test
  void buildsTheKeysOverTheConfiguredRangesAndRebuildsTheXmssKeyWhenTheyChange() throws Exception {
    when(slashingProtector.maySignAttestation(any(), any(), any(), any()))
        .thenReturn(SafeFuture.completedFuture(true));
    final PqValidatorKeys first = factory().create(blsPublicKey, seeds);
    final Bytes cache = Bytes.wrap(Files.readAllBytes(cacheFile()));
    final PqKeyRanges otherRanges =
        new PqKeyRanges(PqKeyRange.of(100, 4_195), PqKeyRange.of(5_000, 9_095));

    // The cache is of this seed but over the default leaves
    final PqValidatorKeys other = factory(otherRanges).create(blsPublicKey, seeds);

    assertThat(other.xmssSigner().getPublicKey())
        .isEqualTo(PqDerivedKeys.xmssPublicKey(seeds.xmssSeed(), otherRanges))
        .isNotEqualTo(first.xmssSigner().getPublicKey());
    assertThat(Bytes.wrap(Files.readAllBytes(cacheFile()))).isNotEqualTo(cache);
    final Bytes vrfRoot = PqDerivedKeys.vrfRoot(seeds.vrfSeed(), otherRanges);
    assertThat(other.vrfTree().getRoot()).isEqualTo(vrfRoot);
    final UInt64 vrfSlot = UInt64.valueOf(5_000);
    assertThat(Vrf.verify(vrfRoot, vrfSlot, other.computeVrfProof(vrfSlot))).isTrue();

    final AttestationData data = dataStructureUtil.randomAttestationData(UInt64.ONE);
    final ForkInfo forkInfo = dataStructureUtil.randomForkInfo();
    final XmssSignature signature =
        safeJoin(other.xmssSigner().signAttestationData(data, forkInfo));
    // The first of the key's leaves belongs to its registration
    assertThat(signature.getLeafIndex()).isEqualTo(UInt64.valueOf(101));
    assertThat(
            XmssSignatureVerifier.LEAN_XMSS.verify(
                other.xmssSigner().getPublicKey(),
                new SigningRootUtil(spec).signingRootForSignAttestationData(data, forkInfo),
                signature))
        .isTrue();
  }

  private PqKeyFactory factory() {
    return factory(PqKeyRanges.DEFAULT);
  }

  private PqKeyFactory factory(final PqKeyRanges ranges) {
    return new PqKeyFactory(
        spec,
        slashingProtector,
        new LocalXmssLeafCounters(
            SyncDataAccessor.create(slashingProtectionDir), slashingProtectionDir),
        cacheDir,
        SYNC_RUNNER,
        ranges);
  }

  private Path cacheFile() {
    return cacheDir.resolve(
        blsPublicKey.toBytesCompressed().toUnprefixedHexString() + PqKeyFactory.XMSS_CACHE_SUFFIX);
  }
}
