package com.example.router.model;

import java.util.Map;

public record RoutingRequest(VendorType vendor, Map<String, Object> payload, Map<String, String> headers) {
}
