package com.example.router.service.downstream;

import com.example.router.model.VendorType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.Objects;
import java.util.EnumSet;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "router.downstream")
public record DownstreamProperties(
    @DefaultValue("200") @Min(1) int connectTimeoutMs,
    @DefaultValue("200") @Min(1) int maxConnections,
    @NotNull Map<@NotNull VendorType, @NotNull @Valid VendorConfig> vendors
) {
    public DownstreamProperties {
        vendors = vendors == null ? Map.of() : Map.copyOf(vendors);
    }

    public VendorConfig vendor(VendorType vendor) {
        return Objects.requireNonNull(vendors.get(vendor), () -> "Missing downstream config for vendor " + vendor);
    }

    @AssertTrue(message = "router.downstream.vendors must define every vendor")
    public boolean isAllVendorConfigsPresent() {
        return EnumSet.allOf(VendorType.class).stream().allMatch(vendors::containsKey);
    }

    public record VendorConfig(
        @NotBlank String baseUrl
    ) {
        @AssertTrue(message = "router.downstream.vendors.*.base-url must be an absolute http(s) URL")
        public boolean isBaseUrlValid() {
            if (baseUrl == null || baseUrl.isBlank()) {
                return true;
            }
            try {
                URI uri = URI.create(baseUrl);
                String scheme = uri.getScheme();
                return uri.isAbsolute()
                    && scheme != null
                    && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
            } catch (IllegalArgumentException ex) {
                return false;
            }
        }
    }
}
