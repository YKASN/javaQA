package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChatContextHistoryTest {
    final Json json=new Json(new ObjectMapper());MyBatisDatabase db;Store store;ChatHistory history;
    DataSourceTransactionManager manager;
    ChatCacheSettings cacheSettings(String mode,int rounds){return new ChatCacheSettings(false,false,false,false,false,"off",mode,rounds,262144,1800,21600,"javaqa:test:chat");}
    void setup(String mode)throws Exception{
        var ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql"),new ClassPathResource("schema-chat.sql")).execute(ds);
        var factory=new org.mybatis.spring.SqlSessionFactoryBean();factory.setDataSource(ds);
        var config=new org.apache.ibatis.session.Configuration();config.addMapper(SqlMapper.class);config.setCallSettersOnNulls(true);config.setLocalCacheScope(org.apache.ibatis.session.LocalCacheScope.STATEMENT);factory.setConfiguration(config);
        var session=new org.mybatis.spring.SqlSessionTemplate(factory.getObject());db=new MyBatisDatabase(session.getMapper(SqlMapper.class));manager=new DataSourceTransactionManager(ds);
        history=new ChatHistory(db,json,new ChatHistorySettings(mode,false,"127.0.0.1:1","test_history","test_history",10000,60000,100),manager);
        store=new Store(db,json,history);
        for(String actor:List.of("alice","bob"))db.update("INSERT INTO app_users(id,username,name,email) VALUES(?,?,?,?)",actor,actor,actor,actor+"@example.invalid");
        create("chat");
    }
    void create(String chat){db.update("INSERT INTO app_chats(id,owner_id,title,created_at,updated_at) VALUES(?,'alice','Test conversation',0,0)",chat);}
    void append(String id,String role){store.addMessage("chat",id,role,json.array().add(json.object().put("type","text").put("text",id)),1);}
    ChatContextReader reader(String mode,int rounds){var beans=new StaticListableBeanFactory();var caches=new ChatCaches(mock(StringRedisTemplate.class),json,cacheSettings(mode,rounds),beans.getBeanProvider(org.redisson.api.RedissonClient.class));return new ChatContextReader(store,caches,json);}
    long count(String table){return db.queryForObject("SELECT COUNT(*) FROM "+table,Long.class);}
    @Test void boundedSqlMatchesOriginalLast24IncludingCurrent()throws Exception{
        setup("sync");for(int i=1;i<=80;i++)append("m"+i,i%2==1?"user":"assistant");
        var full=store.messages("chat");var expected=full.subList(full.size()-24,full.size());
        assertEquals(expected,reader("messages",12).read("alice","chat",80));
        assertEquals(80,store.number(store.owned("alice","chat"),"content_version"));
        assertThrows(ApiException.class,()->reader("messages",12).read("bob","chat",80));
    }
    @Test void roundsIncludeUnansweredUsersAndExcludeCurrent()throws Exception{
        setup("sync");append("u1","user");append("a1","assistant");append("u2","user");append("u3","user");append("a3","assistant");append("current","user");
        assertEquals(List.of("u2","u3","a3"),reader("rounds",2).read("alice","chat",6).stream().map(r->r.get("id")).toList());
    }
    @Test void asynchronousAcceptanceIsDurableAndReadRepairIsIdempotent()throws Exception{
        setup("async");append("u1","user");append("a1","assistant");
        assertEquals(0,count("app_messages"));assertEquals(2,count("app_chat_events"));assertEquals(2,history.stats().get("pending"));
        assertEquals(2,store.messages("chat").size());assertEquals(2,count("app_chat_history_inbox"));
        var event=db.queryForList("SELECT * FROM app_chat_events ORDER BY event_offset DESC").getFirst();
        history.consume(event.get("event_id").toString(),event.get("payload_hash").toString());
        history.consume(event.get("event_id").toString(),event.get("payload_hash").toString());
        assertEquals(2,count("app_messages"));assertEquals(0,history.stats().get("pending"));
        assertThrows(ApiException.class,()->history.consume(event.get("event_id").toString(),"f".repeat(64)));
    }
    @Test void rollbackLeavesNoAcceptedEventOrReservedSequence()throws Exception{
        setup("async");new TransactionTemplate(manager).executeWithoutResult(tx->{append("u1","user");tx.setRollbackOnly();});
        assertEquals(0,count("app_chat_events"));assertEquals(0,count("app_chat_outbox"));assertEquals(0,store.number(store.owned("alice","chat"),"next_seq"));
    }
    @Test void shadowProjectionDoesNotReplaceSynchronousHistory()throws Exception{
        setup("shadow");append("u1","user");append("a1","assistant");assertEquals(2,count("app_messages"));assertEquals(0,count("app_chat_history_projection"));
        history.projectChat("chat",2,100);assertEquals(2,count("app_chat_history_projection"));assertEquals(2,count("app_messages"));
    }
    @Test void truncateAndLateDeliveryCannotRestoreDeletedMessages()throws Exception{
        setup("async");append("u1","user");append("a1","assistant");append("u2","user");append("a2","assistant");
        var operations=new ChatOperations(store,json,mock(ChatService.class),mock(ExecutionRegistry.class));
        new TransactionTemplate(manager).executeWithoutResult(tx->operations.truncate("alice","u2","chat"));
        assertEquals(List.of("u1","a1"),store.messages("chat").stream().map(r->r.get("id")).toList());
        var events=db.queryForList("SELECT * FROM app_chat_events ORDER BY event_offset DESC");
        for(var event:events)history.consume(event.get("event_id").toString(),event.get("payload_hash").toString());
        assertEquals(2,count("app_messages"));
        new TransactionTemplate(manager).executeWithoutResult(tx->operations.delete("alice","chat"));
        for(var event:events)history.consume(event.get("event_id").toString(),event.get("payload_hash").toString());
        assertEquals(0,count("app_messages"));assertEquals(0,count("app_chats"));assertEquals(1,count("app_chat_history_tombstones"));
    }
    @Test void brokerFailureUsesBoundedRetriesAndStaleWorkerCannotFinish()throws Exception{
        setup("shadow");append("u1","user");var wire=mock(ChatHistoryTransport.class);
        var beans=new StaticListableBeanFactory(Map.of("wire",wire));var delivery=new ChatHistoryDelivery(history,db,beans.getBeanProvider(ChatHistoryTransport.class),manager);
        var event=db.queryForList("SELECT * FROM app_chat_events").getFirst();String id=event.get("event_id").toString();
        doThrow(new java.io.IOException("controlled failure")).when(wire).send(anyString(),anyString(),anyString());
        for(int i=0;i<5;i++){delivery.publish();db.update("UPDATE app_chat_outbox SET next_attempt_at=0");}
        assertEquals("dead",db.queryForList("SELECT status FROM app_chat_outbox").getFirst().get("status"));
        assertEquals(5,delivery.sendFailures.sum());delivery.retryDead(id);
        db.update("UPDATE app_chat_outbox SET status='sending',worker_token='new',lease_until=?",Json.now()+10000);
        assertEquals(0,delivery.finish(id,"old",true,1));assertEquals(1,delivery.finish(id,"new",true,1));
        // Durable reconciliation can recover even if no broker notification survived.
        delivery.reconcile();assertEquals(1,count("app_chat_history_projection"));
    }
    @Test void oldBacklogRejectsBeforeModelAndSimulatedPartsAreForbidden()throws Exception{
        setup("async");append("u1","user");db.update("UPDATE app_chat_events SET committed_at=0");
        assertEquals("history_capacity_full",assertThrows(ApiException.class,history::admit).getMessage());
        assertThrows(ApiException.class,()->store.addMessage("chat","fake","assistant",json.array().add(json.object().put("simulated",true)),1));
        assertEquals(1,count("app_chat_events"));
    }
    @Test void fullReadRepairMustNotReturnPartialHistory()throws Exception{
        setup("async");append("u1","user");append("a1","assistant");
        var limited=new ChatHistory(db,json,new ChatHistorySettings("async",false,"127.0.0.1:1","t","g",10000,60000,1),manager);
        assertEquals("history_projection_pending",assertThrows(ApiException.class,()->limited.repair("chat")).getMessage());assertEquals(0,count("app_messages"));
    }
}
