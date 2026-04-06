package com.example.router.service.downstream;

import com.example.router.model.RoutingResult;
import java.util.Map;
import lombok.Value;

@Value
public class DownstreamResponse {
    RoutingResult routingResult;
    Map<String, Object> responseBody;
}
