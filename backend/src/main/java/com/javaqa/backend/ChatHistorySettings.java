package com.javaqa.backend;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("javaqa.chat-history")
record ChatHistorySettings(@DefaultValue("sync") String mode,@DefaultValue("false") boolean rocketEnabled,
        @DefaultValue("127.0.0.1:28081") String endpoints,@DefaultValue("javaqa_chat_history_v2") String topic,
        @DefaultValue("javaqa_chat_history_v2") String consumerGroup,@DefaultValue("10000") int maxPending,
        @DefaultValue("60000") long maxAgeMs,@DefaultValue("100") int readRepairLimit) {
    ChatHistorySettings {
        if(!java.util.List.of("sync","shadow","async").contains(mode) || maxPending<1 || maxPending>100000
            || maxAgeMs<1000 || readRepairLimit<1 || readRepairLimit>1000
            || !topic.matches("[A-Za-z0-9_-]{1,100}") || !consumerGroup.matches("[A-Za-z0-9_-]{1,100}"))
            throw new IllegalArgumentException("invalid_chat_history_settings");
    }
}
