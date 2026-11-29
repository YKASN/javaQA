package com.javaqa.backend;

import java.net.URI;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** All limits and provider destinations are server owned. Disabled until configured. */
@Component
class ModelGuardSettings {
    final boolean enabled, simulator, outputIncludesReasoning;
    final String host,password,namespace,providerUrl,providerKey,gatewayToken,account,accounting,maintenanceToken;
    final Set<String> models;
    final int port, workers, attemptMs, idleMs, slowMs, minCalls, windowCalls, openMs, recoveryMs, maxAttempts;
    final int rpm, modelRpm, userRpm, tpm, modelTpm, userTpm, maxOutput, globalSecond, globalMinute, userSecond, userMinute;
    final int upstreamMaxMs;
    final int thinkingAttemptMs,thinkingIdleMs,thinkingSlowMs,thinkingMaxAttempts;
    ModelGuardSettings(Environment e){
        enabled=Boolean.parseBoolean(value(e,"enabled","false"));simulator=Boolean.parseBoolean(value(e,"simulator","false"));
        outputIncludesReasoning=Boolean.parseBoolean(value(e,"output-includes-reasoning","false"));
        host=value(e,"redis-host","127.0.0.1");port=number(e,"redis-port",16380);password=value(e,"redis-password","");
        namespace=value(e,"namespace","javaqa:modelquota:v1:{local-ledger}:");
        providerUrl=value(e,"provider-url","");providerKey=value(e,"provider-key","");gatewayToken=value(e,"gateway-token","");
        maintenanceToken=value(e,"maintenance-token","");
        account=value(e,"account","default");accounting=value(e,"token-accounting","");
        models=new HashSet<>();for(String model:value(e,"models","").split(","))if(!model.isBlank())models.add(model.trim());
        workers=number(e,"workers",32);attemptMs=number(e,"attempt-ms",15000);idleMs=number(e,"idle-ms",5000);
        slowMs=number(e,"slow-ms",6000);minCalls=number(e,"minimum-calls",20);windowCalls=number(e,"window-calls",50);
        openMs=number(e,"open-ms",30000);recoveryMs=number(e,"recovery-ms",240000);maxAttempts=number(e,"max-attempts",2);
        upstreamMaxMs=number(e,"upstream-max-ms",0);
        thinkingAttemptMs=number(e,"thinking-attempt-ms",180000);thinkingIdleMs=number(e,"thinking-idle-ms",30000);
        thinkingSlowMs=number(e,"thinking-slow-ms",60000);thinkingMaxAttempts=number(e,"thinking-max-attempts",16);
        rpm=number(e,"rpm",0);modelRpm=number(e,"model-rpm",0);userRpm=number(e,"user-rpm",0);
        tpm=number(e,"tpm",0);modelTpm=number(e,"model-tpm",0);userTpm=number(e,"user-tpm",0);maxOutput=number(e,"max-output",4096);
        globalSecond=number(e,"global-second",40);globalMinute=number(e,"global-minute",1200);
        userSecond=number(e,"user-second",3);userMinute=number(e,"user-minute",60);
        if(enabled){
            URI uri=URI.create(providerUrl);
            boolean loopback=Set.of("127.0.0.1","localhost","::1","[::1]").contains(Objects.toString(uri.getHost(),""));
            if(uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null
                || !("https".equals(uri.getScheme()) || simulator && loopback && "http".equals(uri.getScheme()))
                || gatewayToken.length()<32 || models.isEmpty() || !accounting.equals("byte-bpe-upper-bound")
                || !Boolean.parseBoolean(e.getProperty("javaqa.model-admission.enabled","false"))
                || workers<1 || workers>32 || attemptMs<50 || attemptMs>180000 || idleMs<20 || slowMs<1
                || minCalls<1 || windowCalls<minCalls || openMs<1 || recoveryMs<0 || recoveryMs>86400000
                || maxAttempts<1 || maxAttempts>8 || maxOutput<1 || maxOutput>32768
                || thinkingAttemptMs<50 || thinkingAttemptMs>180000 || thinkingIdleMs<20 || thinkingSlowMs<1 || thinkingMaxAttempts<1 || thinkingMaxAttempts>64
                || models.size()>32 || models.stream().anyMatch(m->m.length()>200) || account.length()>200
                || !simulator && (upstreamMaxMs<1 || upstreamMaxMs>180000 || recoveryMs<upstreamMaxMs+60000)
                || !simulator && password.length()<32
                || List.of(rpm,modelRpm,userRpm,tpm,modelTpm,userTpm,globalSecond,globalMinute,userSecond,userMinute).stream().anyMatch(n->n<1)
                || !namespace.matches("[A-Za-z0-9:{}_-]{1,150}"))throw new IllegalArgumentException("invalid_model_guard_configuration");
        }
    }
    private static String value(Environment e,String key,String fallback){return e.getProperty("javaqa.model-guard."+key,fallback);}
    private static int number(Environment e,String key,int fallback){return Integer.parseInt(value(e,key,Integer.toString(fallback)));}
}
