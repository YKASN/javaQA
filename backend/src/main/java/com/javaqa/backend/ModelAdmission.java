package com.javaqa.backend;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Instance-local model RPC budget. No JDBC/network work while holding this lock. */
@Component
class ModelAdmission {
    private final boolean enabled;
    private final int limit, queueLimit, userLimit;
    private final long waitNanos;
    private final ReentrantLock lock=new ReentrantLock();
    private final Condition changed=lock.newCondition();
    private final ArrayDeque<Ticket> queue=new ArrayDeque<>();
    private final Map<String,Integer> users=new HashMap<>();
    private final Map<String,Long> rejections=new TreeMap<>();
    private int active, activePeak, queuePeak, userPeak;
    private long accepted, completed, waitSum, waitMax;
    private record Ticket(String actor) {}

    ModelAdmission(@Value("${javaqa.model-admission.enabled:false}") boolean enabled,
        @Value("${javaqa.model-admission.max-active:32}") int active,
        @Value("${javaqa.model-admission.max-queued:16}") int queued,
        @Value("${javaqa.model-admission.max-per-user:3}") int perUser,
        @Value("${javaqa.model-admission.wait-ms:15000}") long waitMs) {
        if(active<1 || active>128 || queued<0 || queued>1000 || perUser<1 || perUser>128 || waitMs<1 || waitMs>30000)
            throw new IllegalArgumentException("invalid_model_admission_configuration");
        this.enabled=enabled;limit=active;queueLimit=queued;userLimit=perUser;waitNanos=waitMs*1_000_000;
    }
    final class Lease implements AutoCloseable {
        private final String actor;
        private final AtomicBoolean closed=new AtomicBoolean();
        private final double waitedMs;
        Lease(String actor,long waited){this.actor=actor;waitedMs=waited/1_000_000.0;}
        double waitedMs(){return waitedMs;}
        @Override public void close(){
            if(!closed.compareAndSet(false,true))return;
            lock.lock();try{active--;completed++;removeUser(actor);changed.signalAll();}finally{lock.unlock();}
        }
    }
    private void addUser(String actor){users.merge(actor,1,Integer::sum);userPeak=Math.max(userPeak,users.get(actor));}
    private void removeUser(String actor){users.computeIfPresent(actor,(key,count)->count==1?null:count-1);}
    private ApiException rejected(String code,int status){rejections.merge(code,1L,Long::sum);return new ApiException(status,code);}
    private Lease admitted(String actor,long waited,boolean alreadyCounted){
        if(!alreadyCounted)addUser(actor);
        active++;activePeak=Math.max(activePeak,active);accepted++;waitSum+=waited;waitMax=Math.max(waitMax,waited);
        return new Lease(actor,waited);
    }
    Lease acquire(String actor,Runnable validate){
        Objects.requireNonNull(actor);Objects.requireNonNull(validate);
        validate.run();
        long started=System.nanoTime();Ticket ticket;
        lock.lock();
        try {
            if(Thread.currentThread().isInterrupted())throw rejected("model_admission_interrupted",503);
            if(!enabled)return admitted(actor,0,false);
            if(users.getOrDefault(actor,0)>=userLimit)throw rejected("model_user_limit",429);
            if(active<limit && queue.isEmpty())return admitted(actor,0,false);
            if(queue.size()>=queueLimit)throw rejected("model_capacity_full",429);
            ticket=new Ticket(actor);queue.addLast(ticket);addUser(actor);queuePeak=Math.max(queuePeak,queue.size());
        }finally{lock.unlock();}
        boolean acquired=false;
        try {
            while(true){
                validate.run(); // Includes current identity/session/execution, outside the state lock.
                lock.lock();
                try {
                    long waited=System.nanoTime()-started;
                    if(waited>=waitNanos)throw rejected("model_queue_timeout",429);
                    if(queue.peekFirst()==ticket && active<limit){
                        queue.removeFirst();acquired=true;changed.signalAll();return admitted(actor,waited,true);
                    }
                    try{changed.awaitNanos(Math.min(waitNanos-waited,500_000_000L));}
                    catch(InterruptedException error){Thread.currentThread().interrupt();throw rejected("model_admission_interrupted",503);}
                }finally{lock.unlock();}
            }
        }finally{
            if(!acquired){lock.lock();try{queue.removeIf(row->row==ticket);removeUser(actor);changed.signalAll();}finally{lock.unlock();}}
        }
    }
    Map<String,Object> snapshot(){
        lock.lock();try{
            return Map.ofEntries(Map.entry("enabled",enabled),Map.entry("max_active",limit),Map.entry("max_queued",queueLimit),Map.entry("max_per_user",userLimit),
                Map.entry("wait_ms",waitNanos/1_000_000),Map.entry("active",active),Map.entry("queued",queue.size()),Map.entry("active_peak",activePeak),
                Map.entry("queued_peak",queuePeak),Map.entry("per_user_inflight_peak",userPeak),Map.entry("tracked_users",users.size()),
                Map.entry("accepted",accepted),Map.entry("completed",completed),Map.entry("rejected",Map.copyOf(rejections)),
                Map.entry("accepted_wait_mean_ms",accepted==0?0:waitSum/1_000_000.0/accepted),Map.entry("accepted_wait_max_ms",waitMax/1_000_000.0));
        }finally{lock.unlock();}
    }
}
