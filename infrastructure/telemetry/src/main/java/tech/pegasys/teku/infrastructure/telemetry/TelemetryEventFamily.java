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

package tech.pegasys.teku.infrastructure.telemetry;

import static com.google.common.base.Preconditions.checkArgument;

import java.util.Set;

/**
 * A registered family of telemetry events, enabled together by its selector in {@code
 * --telemetry-events}.
 *
 * <p>Every event name is {@code <namespace>.<name>}, and each data field of its events is exported
 * as a {@code <namespace>.<field>} log attribute. The namespace is the selector unless the family
 * names another, as the {@code cl} family's {@code eth.cl} does. Before the first event of a family
 * is emitted, its context record ({@link #contextEventName()}) must be published: every record
 * carries the id of the context current when it was emitted.
 *
 * <p>An event belongs to the family its name's namespace names, unless the family is {@linkplain
 * #explicit() explicit}: an explicit family shares its event names with another family of the same
 * namespace, and has its own context, so each of its events names it ({@link
 * TelemetryEvent#inFamily}).
 *
 * @param selector the {@code --telemetry-events} selector
 * @param namespace the prefix of the family's event names and data attributes
 * @param contextEventName the event carrying the family's immutable context
 * @param eventNames every event name of the family, including the context event
 * @param explicit whether events belong to the family only when they name it
 */
public record TelemetryEventFamily(
    String selector,
    String namespace,
    String contextEventName,
    Set<String> eventNames,
    boolean explicit) {

  private static final String NAME = "[a-z][a-z0-9_]*";
  private static final String SELECTOR = NAME + "(-[a-z0-9_]+)*";

  /** A family whose namespace is its selector. */
  public TelemetryEventFamily(
      final String selector, final String contextEventName, final Set<String> eventNames) {
    this(selector, selector, contextEventName, eventNames);
  }

  /** A family that its events' namespace names. */
  public TelemetryEventFamily(
      final String selector,
      final String namespace,
      final String contextEventName,
      final Set<String> eventNames) {
    this(selector, namespace, contextEventName, eventNames, false);
  }

  public TelemetryEventFamily(
      final String selector,
      final String namespace,
      final String contextEventName,
      final Set<String> eventNames,
      final boolean explicit) {
    checkArgument(selector.matches(SELECTOR), "Invalid selector %s", selector);
    checkArgument(
        namespace.matches(NAME + "(\\." + NAME + ")*"), "Invalid namespace %s", namespace);
    this.selector = selector;
    this.namespace = namespace;
    this.contextEventName = contextEventName;
    this.eventNames = Set.copyOf(eventNames);
    this.explicit = explicit;
    checkArgument(
        this.eventNames.contains(contextEventName),
        "Context event %s is not an event of %s",
        contextEventName,
        selector);
    for (final String eventName : this.eventNames) {
      checkArgument(
          eventName.startsWith(namespace + ".")
              && eventName.substring(namespace.length() + 1).matches(NAME),
          "Invalid event name %s for family %s",
          eventName,
          selector);
    }
  }

  /** The {@code <namespace>.} prefix of the family's event names and data attributes. */
  public String attributePrefix() {
    return namespace + ".";
  }
}
