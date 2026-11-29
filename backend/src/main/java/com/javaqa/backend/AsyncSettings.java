package com.javaqa.backend;

import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
class AsyncSettings {
    final boolean kb,redis;
    final String endpoints,kbTopic,group,computeUrl,computeToken;
    final int maxPending,perOwner,maxAttempts;final long maxBytes,leaseMs,deadlineMs;
    AsyncSettings(Environment e){
        kb=e.getProperty("javaqa.async.kb-enabled",Boolean.class,false);
        redis=e.getProperty("javaqa.async.redis-enabled",Boolean.class,false);
        endpoints=e.getProperty("javaqa.async.endpoints","127.0.0.1:28081");
        kbTopic=e.getProperty("javaqa.async.kb-topic","javaqa_kb_index_v3");
        group=e.getProperty("javaqa.async.group","javaqa_async_v3");
        computeUrl=e.getProperty("javaqa.async.compute-url","http://127.0.0.1:18085");
        computeToken=e.getProperty("javaqa.async.compute-token","");
        maxPending=e.getProperty("javaqa.async.max-pending",Integer.class,100);
        perOwner=e.getProperty("javaqa.async.per-owner",Integer.class,4);
        maxAttempts=e.getProperty("javaqa.async.max-attempts",Integer.class,3);
        maxBytes=e.getProperty("javaqa.async.max-bytes",Long.class,1073741824L);
        leaseMs=e.getProperty("javaqa.async.lease-ms",Long.class,60000L);
        deadlineMs=e.getProperty("javaqa.async.deadline-ms",Long.class,3600000L);
        if(maxPending<1||perOwner<1||maxAttempts<1||maxAttempts>10||maxBytes<1||leaseMs<30000||deadlineMs<leaseMs)throw new IllegalArgumentException("invalid_async_budget");
        if(kb && computeToken.length()<32)throw new IllegalArgumentException("async_compute_token_required");
        var uri=java.net.URI.create(computeUrl);
        if(!"http".equals(uri.getScheme())||!java.util.Set.of("127.0.0.1","localhost","[::1]").contains(uri.getHost())
            ||uri.getUserInfo()!=null||uri.getQuery()!=null||uri.getFragment()!=null||!java.util.Set.of("", "/").contains(uri.getPath()))
            throw new IllegalArgumentException("loopback_async_compute_required");
    }
    String topic(String kind){if(!"KB".equals(kind))throw new IllegalArgumentException("document_jobs_only");return kbTopic;}
}
