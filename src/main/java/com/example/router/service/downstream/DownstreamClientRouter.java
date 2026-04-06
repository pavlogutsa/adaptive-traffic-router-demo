package com.example.router.service.downstream;

import com.example.router.model.VendorType;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

@Component
public class DownstreamClientRouter {
    private final Map<VendorType, DownstreamClient> clients;

    public DownstreamClientRouter(List<DownstreamClient> clients) {
        this.clients = clients.stream().collect(Collectors.toMap(DownstreamClient::vendorType, Function.identity()));
    }

    public DownstreamClient clientFor(VendorType vendorType) {
        DownstreamClient client = clients.get(vendorType);
        if (client == null) {
            throw new IllegalArgumentException("No client configured for vendor " + vendorType);
        }
        return client;
    }
}
