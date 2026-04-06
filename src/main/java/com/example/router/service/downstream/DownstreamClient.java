package com.example.router.service.downstream;

import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import com.example.router.model.RoutingRequest;

public interface DownstreamClient {
    VendorType vendorType();

    DownstreamResponse call(RoutingRequest request, ServiceType trafficClass);
}
