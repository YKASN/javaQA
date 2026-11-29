package com.javaqa.backend;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="chat.rocket.endpoints",matches=".+")
class RocketChatHistoryIntegrationTest {
    @Test void actualBrokerDeliversDurableEventsAndDuplicateDoesNotRepeatHistory()throws Exception{
        var fixture=new ChatContextHistoryTest();fixture.setup("async");fixture.append("user","user");fixture.append("assistant","assistant");
        String topic=System.getProperty("chat.rocket.topic","javaqa_chat_history_v2"),group=System.getProperty("chat.rocket.group",topic);
        var settings=new ChatHistorySettings("async",true,System.getProperty("chat.rocket.endpoints"),topic,group,10000,60000,100);
        var wire=new RocketChatHistoryTransport(settings,fixture.json);
        try{
            var first=fixture.db.queryForList("SELECT * FROM app_chat_events ORDER BY event_offset").getFirst();
            wire.send("chat",first.get("event_id").toString(),first.get("payload_hash").toString());
            var delivery=new ChatHistoryDelivery(fixture.history,fixture.db,new StaticListableBeanFactory(Map.of("transport",wire)).getBeanProvider(ChatHistoryTransport.class),fixture.manager);
            assertEquals(0,fixture.count("app_messages"));delivery.publish();delivery.publish();
            assertEquals(2,fixture.db.queryForObject("SELECT COUNT(*) FROM app_chat_outbox WHERE status='sent'",Long.class));
            long deadline=System.nanoTime()+30_000_000_000L;
            while(fixture.count("app_messages")<2 && System.nanoTime()<deadline)wire.poll(fixture.history::consume);
            assertEquals(2,fixture.count("app_messages"));assertEquals(2,fixture.count("app_chat_history_inbox"));
            var event=fixture.db.queryForList("SELECT * FROM app_chat_events ORDER BY event_offset DESC").getFirst();
            wire.send("chat",event.get("event_id").toString(),event.get("payload_hash").toString());
            wire.poll(fixture.history::consume);
            assertEquals(2,fixture.count("app_messages"));assertEquals(0,fixture.history.stats().get("pending"));
        }finally{wire.close();}
    }
}
