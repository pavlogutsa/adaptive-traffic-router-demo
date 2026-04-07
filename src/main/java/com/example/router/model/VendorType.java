package com.example.router.model;

public enum VendorType {
    V1("v1"),
    V2("v2");

    private final String resiliencePrefix;

    VendorType(String resiliencePrefix) {
        this.resiliencePrefix = resiliencePrefix;
    }

    /** Resilience instance key — keyed by vendor only (e.g. "v1", "v2"). */
    public String resilienceKey() {
        return resiliencePrefix;
    }
}
