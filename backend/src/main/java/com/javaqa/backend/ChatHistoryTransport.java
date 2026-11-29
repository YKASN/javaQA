package com.javaqa.backend;

import java.util.function.BiConsumer;

interface ChatHistoryTransport {
    void send(String chat,String eventId,String hash) throws Exception;
    void poll(BiConsumer<String,String> consumer) throws Exception;
    default void sendTurn(String chat,String eventId,String payload) throws Exception {
        throw new UnsupportedOperationException("redis_turn_transport_unavailable");
    }
    default void poll(BiConsumer<String,String> consumer,BiConsumer<String,String> turns) throws Exception {
        poll(consumer);
    }
}
