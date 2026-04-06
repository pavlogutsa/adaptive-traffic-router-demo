package com.example.router.service.downstream;

import java.util.Map;

/**
 * Thrown when a downstream vendor responds with HTTP 4xx or 5xx. Using a typed exception
 * (rather than a return value) ensures the circuit breaker decorator records the call as a
 * failure, which would otherwise be silently counted as success.
 */
public class VendorHttpException extends RuntimeException {
    private final int status;
    private final Map<String, Object> body;

    VendorHttpException(int status, Map<String, Object> body) {
        super("Vendor responded with HTTP " + status);
        this.status = status;
        this.body = body;
    }

    int getStatus() {
        return status;
    }

    Map<String, Object> getBody() {
        return body;
    }
}
