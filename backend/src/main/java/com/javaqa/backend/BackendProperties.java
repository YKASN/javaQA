package com.javaqa.backend;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("javaqa")
public record BackendProperties(String pythonUrl, String agentApiKey, String agentInternalToken,
        String internalToken, String ssoSecret, boolean allowDevLogin, boolean secureCookies,
        String bindHost, String attachmentKey, String attachmentDir, boolean performanceTestEnabled) {}
