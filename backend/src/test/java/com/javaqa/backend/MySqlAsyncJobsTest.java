package com.javaqa.backend;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named="JAVAQA_MYSQL_TEST_URL",matches="jdbc:mysql:.*")
@SpringBootTest(properties={"spring.datasource.url=${JAVAQA_MYSQL_TEST_URL}","spring.datasource.username=${JAVAQA_MYSQL_TEST_USER}","spring.datasource.password=${JAVAQA_MYSQL_TEST_PASSWORD}",
    "javaqa.async.kb-enabled=true","javaqa.async.compute-token=async-compute-fixture-0123456789abcdef",
    "javaqa.async.max-pending=3","javaqa.async.per-owner=2","javaqa.async.max-bytes=100000",
    "javaqa.attachment-key=a2tra2tra2tra2tra2tra2tra2tra2tra2tra2tra2s="})
class MySqlAsyncJobsTest extends AsyncJobsTest {
    @org.junit.jupiter.api.Test
    @EnabledIfEnvironmentVariable(named="JAVAQA_MQ_TEST_ENDPOINT",matches=".+")
    void realRocketMqDuplicateDeliveryCommitsOneBuild()throws Exception{
        var env=new org.springframework.mock.env.MockEnvironment().withProperty("javaqa.async.endpoints",System.getenv("JAVAQA_MQ_TEST_ENDPOINT"))
            .withProperty("javaqa.async.kb-topic","javaqa_async_v3_probe_kb")
            .withProperty("javaqa.async.group","javaqa_async_v3_probe");
        var wire=new RocketAsyncTransport(new AsyncSettings(env),json);
        String id=submit("real-mq");String hash=AsyncJobs.s(jobs.get(id),"input_hash");
        org.mockito.Mockito.when(compute.call(org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.isNull(),org.mockito.ArgumentMatchers.eq("application/json"))).thenReturn(result());
        try{
            var pending=wire.receive("KB");if(pending!=null)delivery.consume("KB",pending);
            wire.send("KB",id,hash);wire.send("KB",id,hash);
            int consumed=0;long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
            while(consumed<2 && System.nanoTime()<deadline){var message=wire.receive("KB");if(message!=null){delivery.consume("KB",message);if(message.job().equals(id))consumed++;}}
            org.assertj.core.api.Assertions.assertThat(consumed).isEqualTo(2);
            org.assertj.core.api.Assertions.assertThat(jobs.view(id)).containsEntry("status","SUCCEEDED").containsEntry("attempts",1L);
            org.assertj.core.api.Assertions.assertThat(jobs.db.queryForObject("SELECT COUNT(*) FROM app_kb_builds WHERE job_id=? AND published=TRUE",Long.class,id)).isEqualTo(1);
        }finally{wire.close();}
    }
}
