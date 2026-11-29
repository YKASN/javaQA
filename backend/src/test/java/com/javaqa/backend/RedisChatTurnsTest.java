package com.javaqa.backend;

import com.fasterxml.jackson.databind.node.ArrayNode;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfSystemProperty(named="chat.redis.port",matches="\\d+")
class RedisChatTurnsTest {
    @Test void hotTurnsUseRedisAndProjectCompletedPairsInOrder()throws Exception{
        var fixture=new ChatContextHistoryTest();fixture.setup("sync");
        var factory=new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1",Integer.getInteger("chat.redis.port")));
        factory.afterPropertiesSet();factory.start();
        RocketChatHistoryTransport broker=null;
        try{
            var redis=new StringRedisTemplate(factory);redis.afterPropertiesSet();
            String namespace="javaqa:test:"+UUID.randomUUID();
            var cache=new ChatCacheSettings(false,false,false,false,false,"off","messages",12,262144,1800,21600,namespace);
            var settings=new ChatHistorySettings("sync",true,"127.0.0.1:1","test_history","test_history",100,60000,100);
            String endpoints=System.getProperty("chat.rocket.endpoints");
            if(endpoints!=null){
                var brokerSettings=new ChatHistorySettings("sync",true,endpoints,System.getProperty("chat.rocket.topic","redis_turn_fixture"),
                    System.getProperty("chat.rocket.group","redis_turn_fixture"),100,60000,100);
                broker=new RocketChatHistoryTransport(brokerSettings,fixture.json);
            }
            var turns=new RedisChatTurns(redis,fixture.store,fixture.json,fixture.manager,settings,cache,true);
            var executions=new ExecutionRegistry(fixture.store);
            var chats=new ChatService(fixture.store,fixture.json,null,executions,fixture.manager,null,null,null,fixture.reader("messages",12));
            chats.redisTurns=turns;
            var transaction=new TransactionTemplate(fixture.manager);
            var session=new MockHttpSession();session.setAttribute("actorId","alice");
            var chat=transaction.execute(status->chats.create("alice",fixture.json.object().put("input","first question"),false)).path("id").asText();
            String firstId=turns.draft(chat,1).path("id").asText();
            var first=transaction.execute(status->chats.prepare("alice",chat,input(fixture,firstId,"first question"),session));
            assertEquals(0,fixture.count("app_messages"));
            assertEquals(0,fixture.count("app_chat_events"));
            assertTrue(chats.request(first).path("memory_context").path("tail").isEmpty());
            assertEquals("chat_busy",assertThrows(ApiException.class,()->transaction.execute(status->
                chats.prepare("alice",chat,input(fixture,"second","second question"),session))).getMessage());

            chats.persist(first,parts(fixture,"first answer"));
            var second=transaction.execute(status->chats.prepare("alice",chat,input(fixture,"second","second question"),session));
            var tail=chats.request(second).path("memory_context").path("tail");
            assertEquals("first question",tail.get(0).path("content").asText());
            assertEquals("first answer",tail.get(1).path("content").asText());
            assertEquals(0,fixture.count("app_messages"));
            chats.persist(second,parts(fixture,"second answer"));

            var wire=mock(ChatHistoryTransport.class);
            List<String> bodies=new ArrayList<>();
            doThrow(new IllegalStateException("broker offline"))
                .doAnswer(call->{bodies.add(call.getArgument(2));return null;}).when(wire).sendTurn(eq(chat),anyString(),anyString());
            assertThrows(IllegalStateException.class,()->turns.publish(wire));
            assertEquals(4,turns.pending(chat).size());
            assertEquals(0,fixture.count("app_messages"));
            // Advance this fixture's retry eligibility without sleeping for the retry interval.
            redis.opsForZSet().add(namespace+":{redis-chat-turns}:due",chat,0);
            turns.publish(wire);
            assertEquals(1,bodies.size());
            String firstEvent=fixture.json.read(bodies.getFirst()).path("event_id").asText();
            deliver(fixture,turns,broker,chat,firstEvent,bodies.getFirst(),2);
            turns.consume(firstEvent,bodies.getFirst());
            assertEquals(2,fixture.count("app_messages"));
            turns.publish(wire);
            assertEquals(2,bodies.size());
            String secondEvent=fixture.json.read(bodies.getLast()).path("event_id").asText();
            deliver(fixture,turns,broker,chat,secondEvent,bodies.getLast(),4);
            assertEquals(List.of(firstId,firstId+":assistant","second","second:assistant"),
                fixture.store.messages(chat).stream().map(row->fixture.store.str(row,"id")).toList());
            assertFalse(turns.pendingWrites(chat));
            assertEquals(2,fixture.count("app_chat_history_inbox"));

            var operations=new ChatOperations(fixture.store,fixture.json,chats,executions);
            operations.redisTurns=turns;
            transaction.executeWithoutResult(status->operations.truncate("alice","second:assistant",chat));
            var regenerated=transaction.execute(status->chats.prepare("alice",chat,input(fixture,"second","second question"),session));
            assertTrue(regenerated.existingUser());
            chats.persist(regenerated,parts(fixture,"regenerated answer"));
            turns.publish(wire);
            String regeneratedEvent=fixture.json.read(bodies.getLast()).path("event_id").asText();
            assertNotEquals(secondEvent,regeneratedEvent);
            deliver(fixture,turns,broker,chat,regeneratedEvent,bodies.getLast(),4);
            assertEquals("regenerated answer",ChatContextReader.text(fixture.json.read(
                fixture.store.str(fixture.store.messages(chat).getLast(),"parts"))));
        }finally{if(broker!=null)broker.close();factory.destroy();}
    }

    private void deliver(ChatContextHistoryTest fixture,RedisChatTurns turns,RocketChatHistoryTransport broker,
                         String chat,String event,String raw,int expected)throws Exception{
        if(broker==null){turns.consume(event,raw);return;}
        broker.sendTurn(chat,event,raw);
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        while(fixture.count("app_messages")<expected && System.nanoTime()<deadline)
            broker.poll((id,hash)->fail("Unexpected legacy history event"),turns::consume);
        assertEquals(expected,fixture.count("app_messages"));
    }

    private ArrayNode parts(ChatContextHistoryTest fixture,String text){
        return fixture.json.array().add(fixture.json.object().put("type","text").put("text",text));
    }
    private com.fasterxml.jackson.databind.JsonNode input(ChatContextHistoryTest fixture,String id,String text){
        var message=fixture.json.object().put("id",id).put("role","user");
        message.set("parts",parts(fixture,text));
        return fixture.json.object().set("messages",fixture.json.array().add(message));
    }
}
