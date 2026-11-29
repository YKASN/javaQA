package com.javaqa.backend;

import io.lettuce.core.ClientOptions;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.context.annotation.*;

@Configuration
class RedisConfiguration {
    @Bean LettuceClientConfigurationBuilderCustomizer boundedRedisClient(){
        return builder->builder.clientOptions(ClientOptions.builder().requestQueueSize(32)
            .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS).build());
    }
}
