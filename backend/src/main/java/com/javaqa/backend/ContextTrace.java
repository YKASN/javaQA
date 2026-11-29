package com.javaqa.backend;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** Numeric performance-probe diagnostics only; never stores identity or authorization. */
final class ContextTrace {
    private static final ThreadLocal<Map<String,Double>> CURRENT=new ThreadLocal<>();
    private static final ThreadLocal<Map<String,Long>> COUNTS=new ThreadLocal<>();
    private static final ThreadLocal<String> ID=new ThreadLocal<>(),PHASE=new ThreadLocal<>();
    private static final ThreadLocal<Long> START=new ThreadLocal<>(),AFTER=new ThreadLocal<>();
    static void begin(){CURRENT.set(new LinkedHashMap<>());COUNTS.set(new LinkedHashMap<>());ID.set(Json.id());PHASE.set("http_before");START.set(System.nanoTime());AFTER.remove();}
    static long started(){return START.get()==null?System.nanoTime():START.get();}
    static void afterController(){if(active())AFTER.set(System.nanoTime());}
    static Long afterStarted(){return AFTER.get();}
    static boolean active(){return CURRENT.get()!=null;}
    static String id(){return ID.get();}
    static String phase(){return PHASE.get();}
    static void phase(String value){if(active())PHASE.set(value);}
    static Map<String,Long> counts(){var value=COUNTS.get();return value==null?Map.of():Map.copyOf(value);}
    static void clear(){CURRENT.remove();COUNTS.remove();ID.remove();PHASE.remove();START.remove();AFTER.remove();}
    static Map<String,Double> snapshot(){var value=CURRENT.get();return value==null?Map.of():Map.copyOf(value);}
    static <T> T measure(String name,Supplier<T> work){
        var value=CURRENT.get();if(value==null)return work.get();long start=System.nanoTime();
        try{return work.get();}finally{record(name,start);}
    }
    static Map<String,Long> jvm(){
        long count=0,time=0;for(var gc:java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()){count+=Math.max(0,gc.getCollectionCount());time+=Math.max(0,gc.getCollectionTime());}
        var os=(com.sun.management.OperatingSystemMXBean)java.lang.management.ManagementFactory.getOperatingSystemMXBean();
        return Map.of("process_cpu_ns",os.getProcessCpuTime(),"heap_used_bytes",java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed(),"gc_count",count,"gc_time_ms",time);
    }
    static void record(String name,long start){var value=CURRENT.get();if(value!=null){value.merge(name,(System.nanoTime()-start)/1_000_000.0,Double::sum);COUNTS.get().merge(name,1L,Long::sum);}}
    static void run(String name,Runnable work){measure(name,()->{work.run();return null;});}
}
