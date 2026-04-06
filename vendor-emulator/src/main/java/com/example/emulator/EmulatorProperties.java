package com.example.emulator;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds {@code emulator.vendor-name} from application.yml / environment.
 * Set {@code VENDOR_NAME} environment variable (or {@code emulator.vendor-name} property)
 * to identify which vendor this container represents (e.g. V1, V2).
 */
@ConfigurationProperties("emulator")
public record EmulatorProperties(String vendorName) {}
