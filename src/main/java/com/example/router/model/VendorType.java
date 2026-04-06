package com.example.router.model;

public enum VendorType {
    V1("v1"),
    V2("v2");

    public final String resiliencePrefix;

    VendorType(String resiliencePrefix) {
        this.resiliencePrefix = resiliencePrefix;
    }

    public String resilienceKey(ServiceType trafficClass) {
        return resiliencePrefix + "-" + trafficClass.name();
    }
}
