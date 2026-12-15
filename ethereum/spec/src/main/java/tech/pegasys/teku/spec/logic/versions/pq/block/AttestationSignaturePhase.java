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

package tech.pegasys.teku.spec.logic.versions.pq.block;

import java.util.Optional;
import java.util.OptionalLong;

/**
 * Lets a caller observe the ordinary attestation signature phase of the PQ block validations it
 * runs on its own thread, as the orbit telemetry profile measures it. The phase is the checking of
 * the block's attestation signatures in {@link BlockProcessorPq#verifyBlockSignatures}; the block
 * signature, the RANDAO VRF proof, slashings and the bid are outside it. Validation with no
 * observer installed is unchanged.
 */
public final class AttestationSignaturePhase {

  private static final ThreadLocal<Observer> OBSERVER = new ThreadLocal<>();

  private AttestationSignaturePhase() {}

  /** Told about one block's attestation signature phase, on the validating thread. */
  public interface Observer {

    /** The phase begins: before the first attestation is indexed and its signatures checked. */
    void phaseStarted();

    /** The XMSS verification of one signature position begins. */
    void verificationStarted();

    /**
     * The phase decided.
     *
     * @param valid whether every attestation signature verified
     * @param inputSignatures the signatures the block's attestations carry, if the phase reached
     *     every attestation
     */
    void phaseFinished(boolean valid, OptionalLong inputSignatures);

    /** The phase failed with an error rather than a decision. */
    void phaseFailed(RuntimeException error);
  }

  /** Work that may throw a checked exception. */
  @FunctionalInterface
  public interface Work<T, E extends Exception> {
    T run() throws E;
  }

  /** Runs {@code work} with {@code observer} told about the phases it runs on this thread. */
  public static <T, E extends Exception> T observe(final Observer observer, final Work<T, E> work)
      throws E {
    final Observer previous = OBSERVER.get();
    OBSERVER.set(observer);
    try {
      return work.run();
    } finally {
      if (previous == null) {
        OBSERVER.remove();
      } else {
        OBSERVER.set(previous);
      }
    }
  }

  static Optional<Observer> current() {
    return Optional.ofNullable(OBSERVER.get());
  }
}
