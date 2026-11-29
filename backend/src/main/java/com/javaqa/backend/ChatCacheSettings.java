package com.javaqa.backend;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("javaqa.chat-cache")
record ChatCacheSettings(@DefaultValue("false") boolean contextEnabled,
        @DefaultValue("false") boolean detailEnabled, @DefaultValue("false") boolean metadataEnabled,
        @DefaultValue("false") boolean negativeEnabled, @DefaultValue("false") boolean redissonEnabled,
        @DefaultValue("off") String bloomMode, @DefaultValue("messages") String windowMode,
        @DefaultValue("12") int rounds, @DefaultValue("262144") int maxBytes,
        @DefaultValue("1800") int idleSeconds, @DefaultValue("21600") int hardSeconds,
        @DefaultValue("javaqa:chat:v2") String namespace) {
    ChatCacheSettings {
        if(!namespace.matches("javaqa:[A-Za-z0-9:_-]{1,80}") || !java.util.List.of("off","shadow").contains(bloomMode)
                || !java.util.List.of("messages","rounds").contains(windowMode) || rounds<1 || rounds>24
                || maxBytes<1024 || maxBytes>1048576 || idleSeconds<1 || hardSeconds<idleSeconds)
            throw new IllegalArgumentException("invalid_chat_cache_settings");
        if(bloomMode.equals("shadow") && !redissonEnabled)throw new IllegalArgumentException("bloom_requires_redisson");
    }
}
