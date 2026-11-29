package com.javaqa.backend;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.test.context.*;

/** The same enabled-cache/async HTTP contracts against a separately provisioned MySQL schema. */
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named="JAVAQA_CHAT_MYSQL_URL",matches="jdbc:mysql:.*")
@TestPropertySource(properties={"spring.datasource.url=${JAVAQA_CHAT_MYSQL_URL}",
    "spring.datasource.username=${JAVAQA_CHAT_MYSQL_USER}","spring.datasource.password=${JAVAQA_CHAT_MYSQL_PASSWORD}",
    "javaqa.chat-cache.namespace=javaqa:feature-test:mysql:chat:v2"})
class MySqlChatFeatureIntegrationTest extends ChatFeatureIntegrationTest {}
