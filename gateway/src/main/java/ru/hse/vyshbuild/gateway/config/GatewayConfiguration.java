package ru.hse.vyshbuild.gateway.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class GatewayConfiguration {
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
