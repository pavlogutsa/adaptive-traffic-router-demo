package com.example.router.service.downstream;

import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.ReadTimeoutHandler;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

@Configuration
public class DownstreamWebClientConfig {
    @Bean
    public WebClient.Builder downstreamWebClientBuilder(DownstreamProperties properties) {
        ConnectionProvider provider = ConnectionProvider.builder("downstream-pool")
            .maxConnections(properties.getMaxConnections())
            .pendingAcquireTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()))
            .build();

        HttpClient httpClient = HttpClient.create(provider)
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, properties.getConnectTimeoutMs())
            .responseTimeout(Duration.ofMillis(properties.getTimeoutMs()))
            .doOnConnected(conn -> conn.addHandlerLast(new ReadTimeoutHandler(properties.getTimeoutMs(), TimeUnit.MILLISECONDS)));

        return WebClient.builder()
            .clientConnector(new ReactorClientHttpConnector(httpClient));
    }
}
