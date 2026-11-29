package com.javaqa.backend;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableConfigurationProperties({ChatCacheSettings.class,ChatHistorySettings.class})
class ChatCacheConfiguration {
    @Bean(destroyMethod="shutdown")
    @ConditionalOnProperty(name="javaqa.chat-cache.redisson-enabled",havingValue="true")
    RedissonClient chatRedisson(RedisProperties redis) {
        var config=new Config().setThreads(2).setNettyThreads(2);
        var server=config.useSingleServer().setAddress((redis.getSsl().isEnabled()?"rediss://":"redis://")+redis.getHost()+":"+redis.getPort())
            .setDatabase(redis.getDatabase()).setConnectionMinimumIdleSize(1).setConnectionPoolSize(4)
            .setSubscriptionConnectionMinimumIdleSize(1).setSubscriptionConnectionPoolSize(2)
            .setConnectTimeout(200).setTimeout(100).setRetryAttempts(0);
        if(redis.getPassword()!=null)server.setPassword(redis.getPassword());
        if(redis.getUsername()!=null)server.setUsername(redis.getUsername());
        // Lazy connection: a missing cache must not prevent the authoritative API from starting.
        config.setLazyInitialization(true);
        return Redisson.create(config);
    }
    @Bean(name="chatMaintenanceScheduler") ThreadPoolTaskScheduler chatMaintenanceScheduler(){
        var scheduler=new ThreadPoolTaskScheduler();scheduler.setPoolSize(3);scheduler.setThreadNamePrefix("chat-maintenance-");
        scheduler.setDaemon(true);scheduler.setWaitForTasksToCompleteOnShutdown(false);return scheduler;
    }
}
