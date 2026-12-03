# PQ validator keys: keystore format, generation and loading

Status: Teku-specific, version 1. No cross-client standard exists yet (see `pq-fork-plan.md` §5.7 and §5.8). Use it on devnets only.

A PQ validator has two independent 32-byte secrets (consensus-specs `pq` validator.md, "Initialization"):

- the **XMSS seed**, which is the leanXMSS private key; the 32-byte **XMSS public key** is derived from it;
- the **VRF seed**, from which the validator's VRF tree is derived; the tree's root is the **VRF root**.

The validator registers both public values. EIP-8483 `pq_data` is `xmss_pubkey ‖ vrf_root` (64 bytes). A post-fork deposit has `pubkey = XMSS_DEPOSIT_PREFIX ‖ xmss_pubkey` (16 zero bytes, then the key) and `signature = vrf_root ‖ 64 zero bytes`.

## Files

Each validator has three files:

| File | Contents | Where |
|---|---|---|
| `<name>.pq-keystore` | The encrypted seeds and their public values (JSON, below) | Next to the validator's BLS keystore `<name>.json` |
| `<name>.vrf-cache` | Saved VRF tree nodes (binary, below) | Next to the BLS keystore |
| `<xmss pubkey hex>.xmss-leaves` | The leaf record: which leaves have been signed, and with what | The slashing-protection directory (`LocalXmssLeafProtector`, phase 9b) |

Neither PQ file name ends in `.json`, so `--validator-keys` directory scans do not mistake them for BLS keystores. The PQ keystore is encrypted with **the same password as its BLS keystore**, so no extra password file is needed.

Keys generated for new validators without a BLS key are named `pq_<xmss pubkey hex>`. The validator client cannot load them yet: that needs index-first validator identity (phase 9a).

## Keystore (`.pq-keystore`), version 1

```json
{
  "format": "teku-pq-validator-keystore",
  "version": 1,
  "xmss_pubkey": "<32 bytes, hex, no 0x>",
  "vrf_root": "<32 bytes, hex, no 0x>",
  "bls_pubkey": "<48 bytes, hex, no 0x; optional>",
  "crypto": { "kdf": {...}, "checksum": {...}, "cipher": {...} },
  "uuid": "<random UUID>"
}
```

- `crypto` is an EIP-2335 `crypto` object, produced and checked by `infrastructure/bls-keystore` `KeyStore`. Its secret is the **64 bytes `xmss_seed ‖ vrf_seed`**. AES-128-CTR is a stream cipher, so the ciphertext is 64 bytes as well. The generator uses PBKDF2-HMAC-SHA256 with `c = 262144`. Loaders accept any KDF that EIP-2335 allows.
- `bls_pubkey` names the BLS validator these keys belong to. Validators that exist before the PQ fork carry it. The loader refuses a PQ keystore whose `bls_pubkey` differs from its BLS keystore's.
- `format` and `version` identify the format. A loader rejects any other `format`, and any `version` it does not know. A change that older loaders must not read gets a new `version`.
- The public fields are **not authenticated**, as with `pubkey` in EIP-2335. The loader checks each one against the decrypted seeds (below).

Code: `tech.pegasys.teku.bls.keystore.pq.PqKeyStore` and `PqKeyStoreData`.

## VRF cache (`.vrf-cache`)

The cache holds the 2^15 nodes at height 16 of the depth-31 VRF tree, concatenated left to right: 32 bytes each, 1 MiB in all. It is `VrfTree.getCachedNodes()` at `VrfTree.DEFAULT_CACHED_HEIGHT`. It has no header, because it is derived data. With it, a VRF proof costs one 2^16-leaf subtree instead of the whole tree. Deriving it from the seed hashes about 2^32 leaves.

If the cache is missing, the loader rebuilds it from the seed and saves it. That takes minutes, and the loader logs a warning first. A cache of the wrong size is rejected.

## Generation

```
teku internal-tools validator-tools generate-pq-keys \
  --bls-keystores=<KEY_DIR>:<PASS_DIR> \
  --registration-data-file=pq-registrations.json
```

- `--bls-keystores` takes the same `<keys>:<passwords>` pairs as `--validator-keys`. For each BLS keystore it writes `<name>.pq-keystore` and `<name>.vrf-cache` next to it, encrypted with that keystore's password.
- Before generating anything, it checks every password and that no PQ file exists already. It never replaces a PQ keystore, since one that exists may hold seeds that are already registered.
- `--number-of-validators=N --keys-output-path=<DIR> --encrypted-keystore-validator-password-file=<FILE>` instead generates keys for new validators without a BLS key.
- `--registration-data-file` writes, for each validator, `bls_pubkey` (if any), `xmss_pubkey`, `vrf_root`, `pq_data`, `deposit_pubkey`, `deposit_signature` and the keystore path.
- Both seeds come from `SecureRandom`. The command prints progress while deriving each VRF tree. Deriving one tree uses every core: one key took 131 s of wall time and about 22 CPU-minutes on a 16-core Apple Silicon machine (2026-11-20, partly overlapped with other work), so budget minutes per validator.

The command is hidden and marked not for production, like `generate-keys`.

## Loading

When the network schedules the PQ fork, `ValidatorClientService` creates a `LocalXmssLeafProtector` in the slashing-protection directory. `LocalValidatorSource` then looks for a `.pq-keystore` next to each local BLS keystore, for both `--validator-keys` and keymanager-managed keystores. If it finds one, `PqValidatorKeyLoader`:

1. reads the keystore and checks that its `bls_pubkey`, if present, is the BLS keystore's;
2. decrypts it with the BLS keystore's password;
3. reads the VRF cache, recomputes one random cached node from the VRF seed (2^16 hashes), and checks that the cached nodes open to the keystore's `vrf_root`. If the cache is missing, it rebuilds it instead;
4. loads the leanXMSS key, which builds its top tree and takes seconds, and checks that its public key is `xmss_pubkey`;
5. builds a `LocalXmssSigner` from the key, the VRF tree and the shared leaf protector.

The signer is available as `Validator.getXmssSigner()`. Any mismatch fails validator loading with an `InvalidConfigurationException`, just as a bad BLS keystore does.

On networks without a PQ fork, PQ files are ignored and nothing touches the native leanXMSS library.

## Keys derived from the BLS key (devnets)

The PQ devnet genesis tool (ethpandaops `eth-beacon-genesis`, `pq` branch, used by the `ethereum-genesis-generator` `pq` image) doesn't write PQ keystores. It derives each genesis validator's PQ keys from the validator's BLS secret key `sk` (32 bytes, big-endian), at `m/12381/3600/i/0/0` for a mnemonic:

- XMSS seed: `sha256("leanxmss-seed" ‖ sk)`;
- VRF seed: `sha256("vrf-seed" ‖ sk)`, with the spec's depth-31 Keccak-256 VRF tree.

The hidden flag `--Xvalidators-pq-keys-derived-from-bls-key` makes Teku do the same for any local BLS keystore that has no `.pq-keystore` next to it (`PqKeyStoreSecrets.deriveFromBlsSecretKey`). A `.pq-keystore`, where present, still wins. The flag is off by default: with it, anyone who has the BLS key has the PQ keys too, so it is for devnets only.

- There are no declared public values to check derived keys against. A key that doesn't match the genesis just finds no validator index, and the validator gets no PQ duties.
- The VRF tree of each derived key is saved in `<validator data dir>/pq-derived-vrf-cache/<bls pubkey>.vrf-cache`, not next to the keystore, which may be read-only. The first start derives it: about 2^32 Keccak-256 hashes, roughly 75 seconds per key on a 16-core machine (`VrfKeccak`). Later starts read it back.
- **Precomputed VRF states** (`--Xvalidators-pq-vrf-state-url`, ethereum-package's `vrf_state_url`) save that derivation. The file holds 1028 bytes per genesis validator index: the VRF root, a 4-byte slot (0), then the 31 siblings of leaf 0 from height 0 up. Teku fetches the whole file once (10 MB for the package's 10,000 keys) when a derived key has neither a saved tree nor a saved state, picks each key's entry by checking that the entry's siblings open the key's own leaf 0 to the entry's root, and saves it as `<bls pubkey>.vrf-state` next to the trees. `VrfLeafZeroState` then builds a slot's proof from the stored siblings, the path of leaf 0, and the subtrees right of leaf 0 below the slot's top bit: about `slot` hashes at most, which stays cheap on a young devnet but grows with the slot. If the file can't be fetched or holds no entry for a key, that key's tree is derived as before. A key without the flag still reads a saved state.
- Checked against a real genesis: for the generator's test mnemonic, the derived XMSS public key of validator 0 is the one its genesis registered, and the VRF seed is the one its VRF test pins (`PqValidatorKeyLoaderTest`, `PqKeyStoreSecretsTest`, `VrfTreeTest`).

## ERC-8519 keystores (pq-devnet-2)

[ERC-8519](https://github.com/ethereum/ERCs/blob/c3874cb53668850bddb0409aa4e27bfcfa0670e9/ERCS/erc-8519.md) is the cross-client keystore for PQ keys derived with ERC-8517. It is an EIP-2335 keystore with `version` 5, `scheme` `leanxmss`, the 32-byte leanXMSS public key as `pubkey`, and the ERC-8517 account seed as its secret, encrypted with `aes-256-ctr` under a 64-byte decryption key (`dklen` 64; the cipher key is bytes 0-32, the checksum covers bytes 32-64). There is no BLS key. ethereum-package (`pq` branch, 85627e652) gives every client these keystores on PQ networks, in the usual `--validator-keys` keys and secrets directories.

`LocalValidatorSource` reads a keystore's `version` before anything else, and sends version 5 files to `PqValidatorKeyLoader.loadErc8519`, which:

1. refuses a keystore whose ERC-8517 `path` names a builder (role 1) or another chain than the network's `DEPOSIT_CHAIN_ID`, or whose `path` is neither empty nor a valid ERC-8517 path. A keystore with an empty path (ERC-8519's "unknown") is loaded as a validator;
2. decrypts the account seed and expands the leanXMSS and VRF seeds from it (`Erc8517.validatorSecrets`);
3. builds the signer as for derived keys: the VRF tree from a saved tree, a saved state, `--Xvalidators-pq-vrf-state-url` or a full derivation, and the leanXMSS trees from `--Xvalidators-pq-xmss-cache-url` or a build. Both are saved in `<validator data dir>/pq-derived-vrf-cache/`;
4. refuses the keystore if the leanXMSS public key is not its `pubkey`.

The validator client still names validators by BLS public key. A validator from an ERC-8519 keystore gets a stand-in, `XmssOnlySigner.standInPublicKey`: the public key of `sha256("teku-xmss-only-validator-identity" ‖ xmss_pubkey ‖ counter)` for the first counter that is a valid secret key. It names the validator in logs, slashing protection and the keymanager API, and its trees are saved under it. Its index is found by its leanXMSS key, as for any PQ validator. Anyone can compute the stand-in's secret key, so it never signs: the validator's BLS signer, `XmssOnlySigner`, fails every BLS signature. Its PQ duties sign with leanXMSS; duties that still need a BLS signature (a builder registration, a voluntary exit through the BLS CLI) fail for it.

On a network without a PQ fork, a version 5 keystore stops validator loading with an error.

## Not covered yet

- Checking `vrf_root` and `xmss_pubkey` against the validator's registration in the beacon state (`validator_pq_registrations`, or the PQ `Validator` after the fork). That belongs with the duties work (9c) and the pre-fork registration warning.
- Importing, listing or deleting PQ keys through the keymanager API, and deleting the PQ files when a keymanager-managed BLS keystore is deleted.
- Moving the leaf record with the key (no interchange format).
- External signers.
- Importing ERC-8519 keystores through the keymanager API, and voluntary exits of validators with only PQ keys.
