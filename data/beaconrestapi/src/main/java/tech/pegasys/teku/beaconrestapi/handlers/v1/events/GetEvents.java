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

package tech.pegasys.teku.beaconrestapi.handlers.v1.events;

import static tech.pegasys.teku.beaconrestapi.BeaconRestApiTypes.TOPICS_PARAMETER;
import static tech.pegasys.teku.infrastructure.http.ContentTypes.EVENT_STREAM;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_BAD_REQUEST;
import static tech.pegasys.teku.infrastructure.http.HttpStatusCodes.SC_OK;
import static tech.pegasys.teku.infrastructure.http.RestApiConstants.TAG_EVENTS;
import static tech.pegasys.teku.infrastructure.http.RestApiConstants.TAG_VALIDATOR_REQUIRED;

import com.fasterxml.jackson.core.JsonProcessingException;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import tech.pegasys.teku.api.ChainDataProvider;
import tech.pegasys.teku.api.ConfigProvider;
import tech.pegasys.teku.api.DataProvider;
import tech.pegasys.teku.api.NodeDataProvider;
import tech.pegasys.teku.api.SyncDataProvider;
import tech.pegasys.teku.api.response.EventType;
import tech.pegasys.teku.infrastructure.async.AsyncRunner;
import tech.pegasys.teku.infrastructure.events.EventChannels;
import tech.pegasys.teku.infrastructure.restapi.endpoints.EndpointMetadata;
import tech.pegasys.teku.infrastructure.restapi.endpoints.RestApiEndpoint;
import tech.pegasys.teku.infrastructure.restapi.endpoints.RestApiRequest;
import tech.pegasys.teku.infrastructure.restapi.openapi.response.EventStreamResponseContentTypeDefinition;
import tech.pegasys.teku.infrastructure.time.TimeProvider;
import tech.pegasys.teku.spec.Spec;

public class GetEvents extends RestApiEndpoint {
  public static final String ROUTE = "/eth/v1/events";
  private static final Set<String> LIGHT_CLIENT_TOPICS =
      Set.of(
          EventType.light_client_finality_update.name(),
          EventType.light_client_optimistic_update.name());
  private final EventSubscriptionManager eventSubscriptionManager;
  private final boolean lightClientEnabled;

  public GetEvents(
      final Spec spec,
      final DataProvider dataProvider,
      final EventChannels eventChannels,
      final AsyncRunner asyncRunner,
      final TimeProvider timeProvider,
      final int maxPendingEvents,
      final boolean lightClientEnabled) {
    this(
        spec,
        dataProvider.getNodeDataProvider(),
        dataProvider.getChainDataProvider(),
        dataProvider.getSyncDataProvider(),
        dataProvider.getConfigProvider(),
        eventChannels,
        asyncRunner,
        timeProvider,
        maxPendingEvents,
        lightClientEnabled);
  }

  GetEvents(
      final Spec spec,
      final NodeDataProvider nodeDataProvider,
      final ChainDataProvider chainDataProvider,
      final SyncDataProvider syncDataProvider,
      final ConfigProvider configProvider,
      final EventChannels eventChannels,
      final AsyncRunner asyncRunner,
      final TimeProvider timeProvider,
      final int maxPendingEvents,
      final boolean lightClientEnabled) {
    super(
        EndpointMetadata.get(ROUTE)
            .operationId("getEvents")
            .summary("Subscribe to node events")
            .description(
                "Provides endpoint to subscribe to beacon node Server-Sent-Events stream. Consumers should use"
                    + " [eventsource](https://html.spec.whatwg.org/multipage/server-sent-events.html#the-eventsource-interface)"
                    + " implementation to listen on those events.\n\n"
                    + "Servers _may_ send SSE comments beginning with `:` for any purpose, including to keep the"
                    + " event stream connection alive in the presence of proxy servers.\n\n"
                    + "__Note:__ blob_sidecar events will be removed at gloas hard fork")
            .tags(TAG_EVENTS, TAG_VALIDATOR_REQUIRED)
            .queryParam(TOPICS_PARAMETER)
            .defaultResponseType(EVENT_STREAM)
            .response(SC_OK, "Request successful", new EventStreamResponseContentTypeDefinition())
            .withBadRequestResponse(Optional.of("The topics supplied could not be parsed"))
            .withChainDataResponses()
            .build());
    eventSubscriptionManager =
        new EventSubscriptionManager(
            spec,
            nodeDataProvider,
            chainDataProvider,
            syncDataProvider,
            configProvider,
            asyncRunner,
            eventChannels,
            timeProvider,
            maxPendingEvents);
    this.lightClientEnabled = lightClientEnabled;
  }

  @Override
  public void handleRequest(final RestApiRequest request) throws JsonProcessingException {
    // The topics have to be checked before the event stream is started, because starting it commits
    // the response and no error can be reported to the client after that point.
    final List<String> topics = request.getQueryParameterList(TOPICS_PARAMETER);
    if (topics.isEmpty()) {
      request.respondError(SC_BAD_REQUEST, "No topics supplied");
      return;
    }
    final Optional<String> invalidTopic =
        topics.stream().filter(topic -> !isSupportedTopic(topic)).findFirst();
    if (invalidTopic.isPresent()) {
      request.respondError(SC_BAD_REQUEST, String.format("Invalid topic: %s", invalidTopic.get()));
      return;
    }
    request.startEventStream(eventSubscriptionManager::registerClient);
  }

  private boolean isSupportedTopic(final String topic) {
    return EventType.isValidTopic(topic)
        && (lightClientEnabled || !LIGHT_CLIENT_TOPICS.contains(topic));
  }
}
