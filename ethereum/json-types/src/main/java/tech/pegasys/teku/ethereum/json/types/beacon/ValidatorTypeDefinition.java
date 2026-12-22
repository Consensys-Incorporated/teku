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

package tech.pegasys.teku.ethereum.json.types.beacon;

import static com.google.common.base.Preconditions.checkArgument;
import static tech.pegasys.teku.infrastructure.json.types.CoreTypes.BOOLEAN_TYPE;
import static tech.pegasys.teku.infrastructure.json.types.CoreTypes.BYTES32_TYPE;
import static tech.pegasys.teku.infrastructure.json.types.CoreTypes.UINT64_TYPE;
import static tech.pegasys.teku.infrastructure.json.types.CoreTypes.UINT8_TYPE;

import java.util.Optional;
import org.apache.tuweni.bytes.Bytes;
import org.apache.tuweni.bytes.Bytes32;
import org.apache.tuweni.bytes.Bytes48;
import tech.pegasys.teku.ethereum.execution.types.Eth1Address;
import tech.pegasys.teku.infrastructure.json.types.DeserializableTypeDefinition;
import tech.pegasys.teku.infrastructure.json.types.StringValueTypeDefinition;
import tech.pegasys.teku.infrastructure.unsigned.UInt64;
import tech.pegasys.teku.spec.constants.PqConstants;
import tech.pegasys.teku.spec.datastructures.state.Validator;
import tech.pegasys.teku.spec.datastructures.state.ValidatorPhase0;
import tech.pegasys.teku.spec.datastructures.state.versions.pq.ValidatorPq;
import tech.pegasys.teku.xmss.XmssConstants;
import tech.pegasys.teku.xmss.XmssPublicKey;

/**
 * The JSON of a validator in the state, BLS-keyed or Izar's, with the fields of the spec's
 * container. A BLS-keyed validator has a 48-byte BLS {@code pubkey} and {@code
 * withdrawal_credentials}. An Izar validator has a {@code version}, a 40-byte XMSS {@code pubkey},
 * its {@code vrf_root} (EIP-8530), an {@code execution_address} and a {@code max_effective_balance}
 * (EIP-8148) instead. The {@code vrf_root} tells a parsed validator's kind.
 */
public class ValidatorTypeDefinition {

  private static final StringValueTypeDefinition<Bytes> PUBKEY_TYPE =
      DeserializableTypeDefinition.string(Bytes.class)
          .formatter(Bytes::toHexString)
          .parser(Bytes::fromHexString)
          .example(
              "0x93247f2209abcacf57b75a51dafae777f9dd38bc7053d1af"
                  + "526f220a7489a6d3a2753e5f3e8b1cfe39b56f43611df74a")
          .description(
              "The validator's public key: a 48-byte BLS public key, or on PQ a 40-byte XMSS public"
                  + " key. Hex encoded with 0x prefix, case insensitive.")
          .format("byte")
          .build();

  private static final StringValueTypeDefinition<Bytes> VRF_ROOT_TYPE =
      DeserializableTypeDefinition.string(Bytes.class)
          .formatter(Bytes::toHexString)
          .parser(Bytes::fromHexString)
          .example("0x" + "cf".repeat(PqConstants.VRF_NODE_SIZE))
          .description(
              "The root of a PQ validator's VRF tree, 40 bytes. Hex encoded with 0x prefix, case"
                  + " insensitive.")
          .format("byte")
          .build();

  /** Lowercase hex, as the SSZ container's JSON. */
  private static final StringValueTypeDefinition<Eth1Address> EXECUTION_ADDRESS_TYPE =
      DeserializableTypeDefinition.string(Eth1Address.class)
          .formatter(address -> address.getWrappedBytes().toHexString())
          .parser(Eth1Address::fromHexString)
          .example("0x1db3439a222c519ab44bb1144fc28167b4fa6ee6")
          .description(
              "The execution address an Izar validator's withdrawals pay to. Hex encoded with 0x"
                  + " prefix.")
          .format("byte")
          .build();

  public static final DeserializableTypeDefinition<Validator> VALIDATOR_TYPE =
      DeserializableTypeDefinition.object(Validator.class, Builder.class)
          .name("StateValidator")
          .initializer(Builder::new)
          .finisher(Builder::build)
          .withOptionalField(
              ValidatorPq.VERSION_FIELD_NAME,
              UINT8_TYPE,
              validator -> izar(validator).map(izar -> (byte) izar.getVersion()),
              Builder::version)
          .withField("pubkey", PUBKEY_TYPE, ValidatorTypeDefinition::getPubkey, Builder::pubkey)
          .withOptionalField(
              ValidatorPq.VRF_ROOT_FIELD_NAME,
              VRF_ROOT_TYPE,
              validator -> izar(validator).map(ValidatorPq::getVrfRoot),
              Builder::vrfRoot)
          .withOptionalField(
              ValidatorPq.EXECUTION_ADDRESS_FIELD_NAME,
              EXECUTION_ADDRESS_TYPE,
              validator -> izar(validator).map(ValidatorPq::getExecutionAddress),
              Builder::executionAddress)
          .withOptionalField(
              ValidatorPq.MAX_EFFECTIVE_BALANCE_FIELD_NAME,
              UINT64_TYPE,
              validator -> izar(validator).map(ValidatorPq::getMaxEffectiveBalance),
              Builder::maxEffectiveBalance)
          .withOptionalField(
              "withdrawal_credentials",
              BYTES32_TYPE,
              validator ->
                  izar(validator).isPresent()
                      ? Optional.empty()
                      : Optional.of(validator.getWithdrawalCredentials()),
              Builder::withdrawalCredentials)
          .withField(
              "effective_balance",
              UINT64_TYPE,
              Validator::getEffectiveBalance,
              Builder::effectiveBalance)
          .withField("slashed", BOOLEAN_TYPE, Validator::isSlashed, Builder::slashed)
          .withField(
              "activation_eligibility_epoch",
              UINT64_TYPE,
              Validator::getActivationEligibilityEpoch,
              Builder::activationEligibilityEpoch)
          .withField(
              "activation_epoch",
              UINT64_TYPE,
              Validator::getActivationEpoch,
              Builder::activationEpoch)
          .withField("exit_epoch", UINT64_TYPE, Validator::getExitEpoch, Builder::exitEpoch)
          .withField(
              "withdrawable_epoch",
              UINT64_TYPE,
              Validator::getWithdrawableEpoch,
              Builder::withdrawableEpoch)
          .build();

  private static Bytes getPubkey(final Validator validator) {
    return validator instanceof ValidatorPq validatorPq
        ? validatorPq.getXmssPublicKey().toBytes()
        : validator.getPubkeyBytes();
  }

  private static Optional<ValidatorPq> izar(final Validator validator) {
    return validator instanceof ValidatorPq validatorPq
        ? Optional.of(validatorPq)
        : Optional.empty();
  }

  static class Builder {
    private Optional<Byte> version = Optional.empty();
    private Bytes pubkey;
    private Optional<Bytes> vrfRoot = Optional.empty();
    private Optional<Eth1Address> executionAddress = Optional.empty();
    private Optional<UInt64> maxEffectiveBalance = Optional.empty();
    private Optional<Bytes32> withdrawalCredentials = Optional.empty();
    private UInt64 effectiveBalance;
    private boolean slashed;
    private UInt64 activationEligibilityEpoch;
    private UInt64 activationEpoch;
    private UInt64 exitEpoch;
    private UInt64 withdrawableEpoch;

    Builder version(final Optional<Byte> version) {
      this.version = version;
      return this;
    }

    Builder executionAddress(final Optional<Eth1Address> executionAddress) {
      this.executionAddress = executionAddress;
      return this;
    }

    Builder maxEffectiveBalance(final Optional<UInt64> maxEffectiveBalance) {
      this.maxEffectiveBalance = maxEffectiveBalance;
      return this;
    }

    Builder pubkey(final Bytes pubkey) {
      this.pubkey = pubkey;
      return this;
    }

    Builder vrfRoot(final Optional<Bytes> vrfRoot) {
      this.vrfRoot = vrfRoot;
      return this;
    }

    Builder withdrawalCredentials(final Optional<Bytes32> withdrawalCredentials) {
      this.withdrawalCredentials = withdrawalCredentials;
      return this;
    }

    Builder effectiveBalance(final UInt64 effectiveBalance) {
      this.effectiveBalance = effectiveBalance;
      return this;
    }

    Builder slashed(final boolean slashed) {
      this.slashed = slashed;
      return this;
    }

    Builder activationEligibilityEpoch(final UInt64 activationEligibilityEpoch) {
      this.activationEligibilityEpoch = activationEligibilityEpoch;
      return this;
    }

    Builder activationEpoch(final UInt64 activationEpoch) {
      this.activationEpoch = activationEpoch;
      return this;
    }

    Builder exitEpoch(final UInt64 exitEpoch) {
      this.exitEpoch = exitEpoch;
      return this;
    }

    Builder withdrawableEpoch(final UInt64 withdrawableEpoch) {
      this.withdrawableEpoch = withdrawableEpoch;
      return this;
    }

    Validator build() {
      if (vrfRoot.isPresent()) {
        checkArgument(
            pubkey.size() == XmssConstants.PUBLIC_KEY_SIZE,
            "An Izar validator's XMSS public key must be %s bytes",
            XmssConstants.PUBLIC_KEY_SIZE);
        checkArgument(
            vrfRoot.get().size() == PqConstants.VRF_NODE_SIZE,
            "An Izar validator's VRF root must be %s bytes",
            PqConstants.VRF_NODE_SIZE);
        return new ValidatorPq(
            version.map(Byte::toUnsignedInt).orElse(0),
            XmssPublicKey.fromBytes(pubkey),
            vrfRoot.get(),
            executionAddress.orElseThrow(),
            maxEffectiveBalance.orElseThrow(),
            effectiveBalance,
            slashed,
            activationEligibilityEpoch,
            activationEpoch,
            exitEpoch,
            withdrawableEpoch);
      }
      checkArgument(pubkey.size() == Bytes48.SIZE, "A validator's BLS public key must be 48 bytes");
      return new ValidatorPhase0(
          Bytes48.wrap(pubkey),
          withdrawalCredentials.orElseThrow(),
          effectiveBalance,
          slashed,
          activationEligibilityEpoch,
          activationEpoch,
          exitEpoch,
          withdrawableEpoch);
    }
  }
}
