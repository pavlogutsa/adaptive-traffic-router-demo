package com.example.router.config;

import com.example.router.ratelimit.AdaptiveRateLimiterProperties;
import com.example.router.ratelimit.RateLimiterProperties;
import com.example.router.service.downstream.DownstreamProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({DownstreamProperties.class, RateLimiterProperties.class, AdaptiveRateLimiterProperties.class})
public class RouterConfig {
}
