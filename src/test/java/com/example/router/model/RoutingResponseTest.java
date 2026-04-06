package com.example.router.model;

import com.example.router.service.downstream.DownstreamResponse;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RoutingResponseTest {

    @Test
    void fromDownstreamResponse_mapsOutcomeAndBody() {
        var downstreamResponse = new DownstreamResponse(
            RoutingResult.OK,
            Map.of("message", "vendor-v1", "valid", true));

        var routingResponse = new RoutingResponse(downstreamResponse);

        assertThat(routingResponse.outcome()).isEqualTo(RoutingResult.OK);
        assertThat(routingResponse.body()).containsEntry("message", "vendor-v1");
        assertThat(routingResponse.body()).containsEntry("valid", true);
    }

    @Test
    void fromDownstreamResponse_mapsRateLimitedOutcome() {
        var downstreamResponse = new DownstreamResponse(
            RoutingResult.RATE_LIMITED,
            Map.of("error", "Rate limited"));

        var routingResponse = new RoutingResponse(downstreamResponse);

        assertThat(routingResponse.outcome()).isEqualTo(RoutingResult.RATE_LIMITED);
        assertThat(routingResponse.body()).containsEntry("error", "Rate limited");
    }
}
