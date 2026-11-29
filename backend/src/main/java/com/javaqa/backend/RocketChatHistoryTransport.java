package com.javaqa.backend;

import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;
import org.apache.rocketmq.client.apis.*;
import org.apache.rocketmq.client.apis.consumer.*;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="javaqa.chat-history.rocket-enabled",havingValue="true")
class RocketChatHistoryTransport implements ChatHistoryTransport {
    private final ChatHistorySettings settings;private final Json json;
    private final ClientServiceProvider provider=ClientServiceProvider.loadService();
    private Producer producer;private SimpleConsumer consumer;
    private long retryAfter;
    private final ThreadPoolExecutor retired=new ThreadPoolExecutor(1,1,30,TimeUnit.SECONDS,new ArrayBlockingQueue<>(1),
        Thread.ofPlatform().daemon(true).name("history-consumer-close-",0).factory(),new ThreadPoolExecutor.AbortPolicy());
    private final Set<SimpleConsumer> closing=ConcurrentHashMap.newKeySet();
    final LongAdder consumerResets=new LongAdder();
    RocketChatHistoryTransport(ChatHistorySettings settings,Json json){this.settings=settings;this.json=json;}
    private ClientConfiguration config(int timeout){return ClientConfiguration.newBuilder().setEndpoints(settings.endpoints()).enableSsl(false)
        .setRequestTimeout(Duration.ofSeconds(timeout)).setMaxStartupAttempts(1).build();}
    private synchronized Producer producer()throws Exception{
        if(producer==null)producer=provider.newProducerBuilder().setClientConfiguration(config(2)).setTopics(settings.topic()).setMaxAttempts(1).build();return producer;
    }
    private synchronized SimpleConsumer consumer()throws Exception{
        if(System.nanoTime()<retryAfter || closing.size()>=2)return null;
        if(consumer==null)try{
            consumer=provider.newSimpleConsumerBuilder().setClientConfiguration(config(5)).setConsumerGroup(settings.consumerGroup())
                .setAwaitDuration(Duration.ofSeconds(5)).setSubscriptionExpressions(Map.of(settings.topic(),new FilterExpression("*",FilterExpressionType.TAG))).build();
        }catch(Exception failure){retryAfter=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);throw failure;}
        return consumer;
    }
    void failed(SimpleConsumer reader){
        synchronized(this){
            if(consumer!=reader)return;
            consumer=null;retryAfter=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
            consumerResets.increment();closing.add(reader);
        }
        // Match document subscription recovery: bounded retirement, no close under the transport lock.
        try{retired.execute(()->{try{reader.close();}catch(Exception ignored){}finally{closing.remove(reader);}});}
        catch(RejectedExecutionException shuttingDown){try{reader.close();}catch(Exception ignored){}finally{closing.remove(reader);}}
    }
    public void send(String chat,String event,String hash)throws Exception{
        producer().send(provider.newMessageBuilder().setTopic(settings.topic()).setMessageGroup(chat).setKeys(event)
            .setBody(json.write(Map.of("schema","chat-history-v2","event_id",event,"payload_hash",hash)).getBytes(StandardCharsets.UTF_8)).build());
    }
    public void poll(BiConsumer<String,String> apply)throws Exception{
        poll(apply,(id,payload)->{throw new ApiException(503,"redis_turn_consumer_unavailable");});
    }
    public void sendTurn(String chat,String event,String payload)throws Exception{
        producer().send(provider.newMessageBuilder().setTopic(settings.topic()).setMessageGroup(chat).setKeys(event)
            .setBody(payload.getBytes(StandardCharsets.UTF_8)).build());
    }
    public void poll(BiConsumer<String,String> apply,BiConsumer<String,String> turns)throws Exception{
        var reader=consumer();if(reader==null)return;
        java.util.List<org.apache.rocketmq.client.apis.message.MessageView> batch;
        try{batch=reader.receive(10,Duration.ofSeconds(15));}
        catch(Exception failure){failed(reader);throw failure;}
        for(var message:batch){
            var body=message.getBody().asReadOnlyBuffer();if(body.remaining()>RedisChatTurns.MAX_EVENT_BYTES)continue;
            byte[] bytes=new byte[body.remaining()];body.get(bytes);String raw=new String(bytes,StandardCharsets.UTF_8);var event=json.read(raw);
            if(event.path("schema").asText().equals("redis-chat-turn-v1")){
                turns.accept(event.path("event_id").asText(),raw);reader.ack(message);continue;
            }
            if(!event.path("schema").asText().equals("chat-history-v2"))continue;
            // ACK only after the journal's projection/checkpoint/inbox transaction commits.
            apply.accept(event.path("event_id").asText(),event.path("payload_hash").asText());reader.ack(message);
        }
    }
    @PreDestroy synchronized void close(){try{if(consumer!=null)consumer.close();}catch(Exception ignored){}try{if(producer!=null)producer.close();}catch(Exception ignored){}retired.shutdown();}
}
