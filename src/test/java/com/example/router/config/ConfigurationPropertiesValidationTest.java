package com.example.router.config;

import com.example.router.model.VendorType;
import com.example.router.ratelimit.RateLimiterProperties;
import com.example.router.service.downstream.DownstreamProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class ConfigurationPropertiesValidationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(
            ConfigurationPropertiesAutoConfiguration.class,
            ValidationAutoConfiguration.class
        ))
        .withUserConfiguration(RouterConfig.class);

    @Test
    void validConfigurationBindsImmutableProperties() {
        contextRunner
            .withPropertyValues(validProperties())
            .run(context -> {
                assertThat(context).hasNotFailed();

                DownstreamProperties downstream = context.getBean(DownstreamProperties.class);
                RateLimiterProperties fixedLimiter = context.getBean(RateLimiterProperties.class);

                assertThat(downstream.vendor(VendorType.V1).baseUrl()).isEqualTo("http://vendor-emulator-v1:8080");
                assertThat(fixedLimiter.rps()).containsEntry(VendorType.V2, 200);
            });
    }

    @Test
    void missingVendorUrlFailsStartup() {
        contextRunner
            .withPropertyValues(
                "router.downstream.vendors.V1.base-url=http://vendor-emulator-v1:8080",
                "router.rate-limiter.rps.V1=100",
                "router.rate-limiter.rps.V2=200"
            )
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasStackTraceContaining("router.downstream.vendors must define every vendor");
            });
    }

    @Test
    void missingVendorRateFailsStartup() {
        contextRunner
            .withPropertyValues(
                "router.downstream.vendors.V1.base-url=http://vendor-emulator-v1:8080",
                "router.downstream.vendors.V2.base-url=http://vendor-emulator-v2:8080",
                "router.rate-limiter.rps.V1=100"
            )
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasStackTraceContaining("router.rate-limiter.rps must define a rate for every vendor");
            });
    }

    @Test
    void invalidAdaptiveThresholdsFailStartup() {
        contextRunner
            .withPropertyValues(validProperties())
            .withPropertyValues(
                "router.adaptive-rate-limiter.healthy-threshold=0.40",
                "router.adaptive-rate-limiter.stressed-threshold=0.50"
            )
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasStackTraceContaining("stressed-threshold must be less than healthy-threshold");
            });
    }

    @Test
    void invalidVendorUrlSchemeFailsStartup() {
        contextRunner
            .withPropertyValues(
                "router.downstream.connect-timeout-ms=200",
                "router.downstream.max-connections=200",
                "router.downstream.vendors.V1.base-url=ftp://vendor-emulator-v1:8080",
                "router.downstream.vendors.V2.base-url=http://vendor-emulator-v2:8080",
                "router.rate-limiter.rps.V1=100",
                "router.rate-limiter.rps.V2=200"
            )
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure()).hasStackTraceContaining(
                    "router.downstream.vendors.*.base-url must be an absolute http(s) URL"
                );
            });
    }

    private String[] validProperties() {
        return new String[] {
            "router.downstream.connect-timeout-ms=200",
            "router.downstream.max-connections=200",
            "router.downstream.vendors.V1.base-url=http://vendor-emulator-v1:8080",
            "router.downstream.vendors.V2.base-url=http://vendor-emulator-v2:8080",
            "router.rate-limiter.rps.V1=100",
            "router.rate-limiter.rps.V2=200",
            "router.adaptive-rate-limiter.enabled=false"
        };
    }
}
