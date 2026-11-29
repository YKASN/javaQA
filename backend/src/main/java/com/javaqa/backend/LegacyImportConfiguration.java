package com.javaqa.backend;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

@Configuration
@ConditionalOnProperty(name="javaqa.import.enabled",havingValue="true")
class LegacyImportConfiguration {
    @Bean org.springframework.context.ApplicationListener<org.springframework.boot.context.event.ApplicationReadyEvent> legacyImport(LegacyImportService service,Environment env,Json json,ConfigurableApplicationContext context){return event->{
        var result=service.migrate(env.getRequiredProperty("javaqa.import.h2-url"),env.getProperty("javaqa.import.user","sa"),env.getProperty("javaqa.import.password",""),env.getRequiredProperty("javaqa.import.attachment-dir"));
        System.out.println("JAVA_PERSISTENCE_IMPORT "+json.write(result));
        if(env.getProperty("javaqa.import.exit",Boolean.class,false)){
            // Let Spring publish its final readiness event before closing this offline importer.
            java.util.concurrent.CompletableFuture.runAsync(()->{
                context.getBeansOfType(org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler.class).values().forEach(scheduler->{scheduler.setWaitForTasksToCompleteOnShutdown(true);scheduler.setAwaitTerminationSeconds(5);scheduler.shutdown();});
                context.close();
            },java.util.concurrent.CompletableFuture.delayedExecutor(250,java.util.concurrent.TimeUnit.MILLISECONDS));
        }
    };}
}
