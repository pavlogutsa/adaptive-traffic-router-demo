package com.example.router.model;

import com.example.router.service.downstream.DownstreamResponse;
import java.util.Map;

public record RoutingResponse(RoutingResult outcome, Map<String, Object> body) {

    public RoutingResponse(DownstreamResponse downstreamResponse) {
        this(downstreamResponse.getRoutingResult(), downstreamResponse.getResponseBody());
    }
}
