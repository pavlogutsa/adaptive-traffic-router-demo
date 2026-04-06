package com.example.emulator;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@EnableConfigurationProperties(EmulatorProperties.class)
public class VendorEmulatorApplication {

    public static void main(String[] args) {
        SpringApplication.run(VendorEmulatorApplication.class, args);
    }
}
