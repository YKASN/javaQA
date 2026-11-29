package com.javaqa.backend;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** Same security and transaction contracts against a real, disposable MySQL schema. */
@ActiveProfiles("mysql")
@EnabledIfEnvironmentVariable(named="JAVAQA_MYSQL_TEST_URL",matches="jdbc:mysql:.*")
@SpringBootTest(properties={"spring.datasource.url=${JAVAQA_MYSQL_TEST_URL}","spring.datasource.username=${JAVAQA_MYSQL_TEST_USER}","spring.datasource.password=${JAVAQA_MYSQL_TEST_PASSWORD}",
    "javaqa.internal-token=persistence-internal-0123456789abcdef0123456789",
    "javaqa.catalog-token=persistence-publisher-0123456789abcdef0123456789",
    "javaqa.attachment-key=a2tra2tra2tra2tra2tra2tra2tra2tra2tra2tra2s="})
class MySqlPersistenceTest extends PersistenceIntegrationTest {}
