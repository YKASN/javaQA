package com.javaqa.backend;

import java.lang.management.ManagementFactory;
import java.util.*;
import javax.sql.DataSource;
import com.zaxxer.hikari.HikariDataSource;
import org.springframework.web.bind.annotation.*;

/** Numeric observability for the existing authenticated, loopback performance profile. */
@RestController
class RuntimeObservationController {
    @org.springframework.beans.factory.annotation.Autowired private ModelGateway modelGateway;
    @org.springframework.beans.factory.annotation.Autowired private ModelQuotaLedger quotaLedger;
    @org.springframework.beans.factory.annotation.Autowired private PythonClient pythonClient;
    private final BackendProperties properties;private final ModelAdmission admission;private final RpcTelemetry rpc;private final DataSource database;private final SqlTelemetry sql;
    RuntimeObservationController(BackendProperties properties,ModelAdmission admission,RpcTelemetry rpc,DataSource database,SqlTelemetry sql){this.properties=properties;this.admission=admission;this.rpc=rpc;this.database=database;this.sql=sql;}
    @GetMapping("/api/performance/runtime")
    Object snapshot(){
        if(!properties.performanceTestEnabled())throw new ApiException(404,"not_found");
        var memory=ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();var threads=ManagementFactory.getThreadMXBean();
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("scope","single-java-instance");result.put("admission",admission.snapshot());result.put("python_rpc",rpc.snapshot());
        result.put("model_gateway",modelGateway.snapshot());result.put("model_quota",quotaLedger.snapshot());
        result.put("python_rpc_deadline_timers_pending",pythonClient.pendingDeadlineTimers());
        result.put("python_rpc_transport",pythonClient.transportSnapshot());
        result.put("sql",sql.snapshot());result.put("sql_observation_enabled",database instanceof ObservedDataSource);
        result.put("jvm",Map.of("heap_used_bytes",memory.getUsed(),"heap_committed_bytes",memory.getCommitted(),"platform_threads",threads.getThreadCount(),"gc_count",ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(g->Math.max(0,g.getCollectionCount())).sum()));
        try{if(database.isWrapperFor(HikariDataSource.class)){var pool=database.unwrap(HikariDataSource.class);var mx=pool.getHikariPoolMXBean();if(mx!=null)result.put("jdbc",Map.of("active",mx.getActiveConnections(),"idle",mx.getIdleConnections(),"total",mx.getTotalConnections(),"waiting",mx.getThreadsAwaitingConnection(),"maximum",pool.getMaximumPoolSize()));}}
        catch(java.sql.SQLException error){result.put("jdbc_unwrap_failed",true);}
        return result;
    }
}
