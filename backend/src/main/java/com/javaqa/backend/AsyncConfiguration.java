package com.javaqa.backend;

import org.springframework.context.annotation.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
class AsyncConfiguration {
    private ThreadPoolTaskScheduler scheduler(String name,int size){var s=new ThreadPoolTaskScheduler();s.setPoolSize(size);s.setThreadNamePrefix(name);s.setDaemon(true);s.setWaitForTasksToCompleteOnShutdown(false);return s;}
    @Bean(name="documentConsumers") ThreadPoolTaskScheduler consumers(){return scheduler("document-consumer-",1);}
    @Bean(name="documentDelivery") ThreadPoolTaskScheduler delivery(){return scheduler("document-delivery-",1);}
    @Bean(name="documentHeartbeats") ThreadPoolTaskScheduler heartbeats(){return scheduler("document-heartbeat-",1);}
}
