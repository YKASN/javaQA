package com.javaqa.backend;

import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.apache.rocketmq.client.apis.*;
import org.apache.rocketmq.client.apis.consumer.*;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="javaqa.async.rocket-enabled",havingValue="true")
class RocketAsyncTransport implements AsyncTransport {
    final AsyncSettings s;final Json json;final ClientServiceProvider provider=ClientServiceProvider.loadService();
    private Producer producer;private final Map<String,SimpleConsumer> consumers=new HashMap<>();
    private final Map<String,Long> retryAfter=new HashMap<>();
    private final java.util.concurrent.ThreadPoolExecutor retired=new java.util.concurrent.ThreadPoolExecutor(2,2,30,
        java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.ArrayBlockingQueue<>(2),
        Thread.ofPlatform().daemon(true).name("document-consumer-close-",0).factory(),new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    private final Set<SimpleConsumer> closing=java.util.concurrent.ConcurrentHashMap.newKeySet();
    final java.util.concurrent.atomic.LongAdder consumerResets=new java.util.concurrent.atomic.LongAdder();
    RocketAsyncTransport(AsyncSettings s,Json json){this.s=s;this.json=json;}
    private ClientConfiguration config(){return ClientConfiguration.newBuilder().setEndpoints(s.endpoints).enableSsl(false).setRequestTimeout(Duration.ofSeconds(5)).setMaxStartupAttempts(1).build();}
    private synchronized Producer producer()throws Exception{
        if(producer==null)producer=provider.newProducerBuilder().setClientConfiguration(config()).setTopics(s.kbTopic).setMaxAttempts(1).build();return producer;
    }
    private synchronized SimpleConsumer consumer(String kind)throws Exception{
        // A proxy restart loses server-side settings. Rebuild failed subscriptions instead of waiting for periodic telemetry.
        if(System.nanoTime()<retryAfter.getOrDefault(kind,0L))return null;
        if(closing.size()>=4)return null;
        if(!consumers.containsKey(kind))try{
            consumers.put(kind,provider.newSimpleConsumerBuilder().setClientConfiguration(config()).setConsumerGroup(s.group+"_"+kind.toLowerCase(Locale.ROOT))
                .setAwaitDuration(Duration.ofSeconds(10)).setSubscriptionExpressions(Map.of(s.topic(kind),new FilterExpression("*",FilterExpressionType.TAG))).build());
        }catch(Exception failure){retryAfter.put(kind,System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2));throw failure;}
        return consumers.get(kind);
    }
    void failed(String kind,SimpleConsumer reader){
        synchronized(this){
            if(consumers.get(kind)!=reader)return;
            consumers.remove(kind);retryAfter.put(kind,System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2));
            consumerResets.increment();closing.add(reader);
        }
        // At most four retired clients; never block send or the other consumer while SDK close waits on I/O.
        try{retired.execute(()->{try{reader.close();}catch(Exception ignored){}finally{closing.remove(reader);}});}
        catch(java.util.concurrent.RejectedExecutionException shuttingDown){try{reader.close();}catch(Exception ignored){}finally{closing.remove(reader);}}
    }
    public void send(String kind,String job,String hash)throws Exception{
        s.topic(kind);producer().send(provider.newMessageBuilder().setTopic(s.topic(kind)).setKeys(job).setBody(json.write(Map.of("schema","document-jobs-v3","job_id",job,"input_hash",hash)).getBytes(StandardCharsets.UTF_8)).build());
    }
    public Delivery receive(String kind)throws Exception{
        s.topic(kind);var reader=consumer(kind);if(reader==null)return null;
        List<org.apache.rocketmq.client.apis.message.MessageView> batch;
        try{batch=reader.receive(1,Duration.ofMillis(s.leaseMs));}
        catch(Exception failure){failed(kind,reader);throw failure;}
        if(batch.isEmpty())return null;var message=batch.getFirst();
        try{
            var buffer=message.getBody().asReadOnlyBuffer();if(buffer.remaining()>2048)throw new IllegalArgumentException();
            var bytes=new byte[buffer.remaining()];buffer.get(bytes);var event=json.read(new String(bytes,StandardCharsets.UTF_8));
            if(!event.path("schema").asText().equals("document-jobs-v3"))throw new IllegalArgumentException();
            String job=Json.required(event,"job_id",64),hash=Json.required(event,"input_hash",64);
            if(!job.matches("[a-f0-9-]{36}")||!hash.matches("[a-f0-9]{64}"))throw new IllegalArgumentException();
            return new Delivery(){public String job(){return job;}public String hash(){return hash;}public void ack()throws Exception{reader.ack(message);}public void renew()throws Exception{reader.changeInvisibleDuration(message,Duration.ofMillis(s.leaseMs));}};
        }catch(RuntimeException poison){reader.ack(message);return null;}
    }
    @PreDestroy synchronized void close(){for(var c:consumers.values())try{c.close();}catch(Exception ignored){}try{if(producer!=null)producer.close();}catch(Exception ignored){}retired.shutdown();}
}
