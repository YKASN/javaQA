package com.javaqa.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import org.apache.rocketmq.client.apis.consumer.SimpleConsumer;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RocketChatHistoryTransportTest {
    RocketChatHistoryTransport wire(){
        return new RocketChatHistoryTransport(Binder.get(new MockEnvironment()).bindOrCreate("javaqa.chat-history",ChatHistorySettings.class),new Json(new ObjectMapper()));
    }
    @Test void defaultsShareTheDocumentProxyButExplicitHistoryOverrideIsRespected(){
        var defaults=Binder.get(new MockEnvironment()).bindOrCreate("javaqa.chat-history",ChatHistorySettings.class);
        var documents=new AsyncSettings(new MockEnvironment());
        assertThat(defaults.endpoints()).isEqualTo(documents.endpoints);
        assertThat(defaults.topic()).isNotEqualTo(documents.kbTopic);
        var override=Binder.get(new MockEnvironment().withProperty("javaqa.chat-history.endpoints","127.0.0.1:39081"))
            .bindOrCreate("javaqa.chat-history",ChatHistorySettings.class);
        assertThat(override.endpoints()).isEqualTo("127.0.0.1:39081");
    }
    @Test void failedSubscriptionIsRetiredOnceAndSlowCloseDoesNotBlockPolling()throws Exception{
        var wire=wire();var broken=mock(SimpleConsumer.class);var healthy=mock(SimpleConsumer.class);
        var closing=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(broken.receive(10,Duration.ofSeconds(15))).thenThrow(new IllegalStateException("lost_server_subscription"));
        doAnswer(c->{closing.countDown();release.await(3,TimeUnit.SECONDS);return null;}).when(broken).close();
        when(healthy.receive(10,Duration.ofSeconds(15))).thenReturn(List.of());
        ReflectionTestUtils.setField(wire,"consumer",broken);
        try{
            assertThatThrownBy(()->wire.poll((id,hash)->{})).hasMessage("lost_server_subscription");
            assertThat(closing.await(1,TimeUnit.SECONDS)).isTrue();
            assertThat(ReflectionTestUtils.getField(wire,"consumer")).isNull();
            // During backoff the unavailable SDK is never contacted, even while close is blocked.
            wire.poll((id,hash)->{throw new AssertionError();});
            wire.failed(broken);assertThat(wire.consumerResets.sum()).isEqualTo(1);
            ReflectionTestUtils.setField(wire,"consumer",healthy);ReflectionTestUtils.setField(wire,"retryAfter",0L);
            wire.failed(broken); // A stale failure cannot evict the replacement.
            wire.poll((id,hash)->{});verify(healthy).receive(10,Duration.ofSeconds(15));
        }finally{release.countDown();wire.close();}
    }
    @Test void retirementBoundStopsClientRecreationUntilOldClosesFinish()throws Exception{
        var wire=wire();var first=mock(SimpleConsumer.class);var second=mock(SimpleConsumer.class);
        var closing=new CountDownLatch(1);var release=new CountDownLatch(1);
        doAnswer(c->{closing.countDown();release.await(3,TimeUnit.SECONDS);return null;}).when(first).close();
        try{
            ReflectionTestUtils.setField(wire,"consumer",first);wire.failed(first);assertThat(closing.await(1,TimeUnit.SECONDS)).isTrue();
            ReflectionTestUtils.setField(wire,"consumer",second);wire.failed(second);
            ReflectionTestUtils.setField(wire,"retryAfter",0L);
            wire.poll((id,hash)->{throw new AssertionError();}); // No unbounded third SDK client.
            assertThat(wire.consumerResets.sum()).isEqualTo(2);verify(second,never()).close();
        }finally{release.countDown();wire.close();}
    }
    @Test void projectionFailureDoesNotAckOrRetireHealthySubscription()throws Exception{
        var wire=wire();var reader=mock(SimpleConsumer.class);var message=mock(MessageView.class);
        when(message.getBody()).thenReturn(ByteBuffer.wrap("{\"schema\":\"chat-history-v2\",\"event_id\":\"event\",\"payload_hash\":\"hash\"}".getBytes(StandardCharsets.UTF_8)));
        when(reader.receive(10,Duration.ofSeconds(15))).thenReturn(List.of(message),List.of());
        ReflectionTestUtils.setField(wire,"consumer",reader);
        try{
            assertThatThrownBy(()->wire.poll((id,hash)->{throw new ApiException(503,"projection_pending");})).hasMessage("projection_pending");
            verify(reader,never()).ack(message);assertThat(wire.consumerResets.sum()).isZero();
            wire.poll((id,hash)->{});wire.poll((id,hash)->{});
            verify(reader,times(3)).receive(10,Duration.ofSeconds(15));
            assertThat(ReflectionTestUtils.getField(wire,"consumer")).isSameAs(reader);
        }finally{wire.close();}
    }
}
