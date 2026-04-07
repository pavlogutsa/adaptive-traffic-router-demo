package com.example.router.model;

import jakarta.validation.constraints.NotNull;
import java.util.Map;

public record RoutingRequest(
        @NotNull VendorType vendor,
        @NotNull Map<String, Object> payload,
        @NotNull Map<String, String> headers) {
}
