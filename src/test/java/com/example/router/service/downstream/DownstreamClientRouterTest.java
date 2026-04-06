package com.example.router.service.downstream;

import com.example.router.model.RoutingRequest;
import com.example.router.model.ServiceType;
import com.example.router.model.VendorType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DownstreamClientRouterTest {

    @Test
    void clientFor_returnsClientForV1() {
        DownstreamClient v1 = new StubClient(VendorType.V1);
        DownstreamClient v2 = new StubClient(VendorType.V2);
        var router = new DownstreamClientRouter(List.of(v1, v2));

        assertThat(router.clientFor(VendorType.V1)).isSameAs(v1);
    }

    @Test
    void clientFor_returnsClientForV2() {
        DownstreamClient v1 = new StubClient(VendorType.V1);
        DownstreamClient v2 = new StubClient(VendorType.V2);
        var router = new DownstreamClientRouter(List.of(v1, v2));

        assertThat(router.clientFor(VendorType.V2)).isSameAs(v2);
    }

    @Test
    void clientFor_unknownVendorThrowsIllegalArgumentException() {
        DownstreamClient v1 = new StubClient(VendorType.V1);
        var router = new DownstreamClientRouter(List.of(v1));

        assertThatThrownBy(() -> router.clientFor(VendorType.V2))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("No client configured");
    }

    private static final class StubClient implements DownstreamClient {
        private final VendorType vendorType;

        StubClient(VendorType vendorType) {
            this.vendorType = vendorType;
        }

        @Override
        public VendorType vendorType() {
            return vendorType;
        }

        @Override
        public DownstreamResponse call(RoutingRequest request, ServiceType trafficClass) {
            throw new UnsupportedOperationException();
        }
    }
}
