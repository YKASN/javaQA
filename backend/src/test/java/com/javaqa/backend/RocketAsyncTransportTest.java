package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.apache.rocketmq.client.apis.consumer.SimpleConsumer;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RocketAsyncTransportTest {
    @SuppressWarnings("unchecked")
    Map<String,SimpleConsumer> slots(RocketAsyncTransport t){return (Map<String,SimpleConsumer>)ReflectionTestUtils.getField(t,"consumers");}
    @Test void failedConsumerIsEvictedOnceAndBackoffDoesNotBlockPolling()throws Exception{
        var wire=new RocketAsyncTransport(new AsyncSettings(new MockEnvironment()),new Json(new ObjectMapper()));
        var broken=mock(SimpleConsumer.class);
        var closing=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(broken.receive(1,Duration.ofMillis(60000))).thenThrow(new IllegalStateException("lost_server_subscription"));
        doAnswer(c->{closing.countDown();release.await(3,TimeUnit.SECONDS);return null;}).when(broken).close();
        slots(wire).put("KB",broken);
        try{
            assertThatThrownBy(()->wire.receive("KB")).hasMessage("lost_server_subscription");
            assertThat(closing.await(1,TimeUnit.SECONDS)).isTrue();
            assertThat(wire.receive("KB")).isNull(); // Backoff; no client creation storm.
            assertThatThrownBy(()->wire.receive("ATTACHMENT")).hasMessage("document_jobs_only");
            wire.failed("KB",broken);assertThat(wire.consumerResets.sum()).isEqualTo(1);
            assertThat(slots(wire)).isEmpty();
        }finally{release.countDown();wire.close();}
    }
    @Test void attachmentTopicCannotBePublishedOrSubscribed()throws Exception{
        var wire=new RocketAsyncTransport(new AsyncSettings(new MockEnvironment()),new Json(new ObjectMapper()));
        try{
            assertThatThrownBy(()->wire.send("ATTACHMENT","job","hash")).hasMessage("document_jobs_only");
            assertThatThrownBy(()->wire.receive("ATTACHMENT")).hasMessage("document_jobs_only");
        }finally{wire.close();}
    }
    @Test void emptyPollKeepsTheRegisteredConsumer()throws Exception{
        var wire=new RocketAsyncTransport(new AsyncSettings(new MockEnvironment()),new Json(new ObjectMapper()));var reader=mock(SimpleConsumer.class);
        when(reader.receive(1,Duration.ofMillis(60000))).thenReturn(List.of());slots(wire).put("KB",reader);
        try{wire.receive("KB");wire.receive("KB");assertThat(wire.consumerResets.sum()).isZero();verify(reader,never()).close();}
        finally{wire.close();}
    }
}
