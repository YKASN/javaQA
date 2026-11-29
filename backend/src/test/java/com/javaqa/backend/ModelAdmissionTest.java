package com.javaqa.backend;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ModelAdmissionTest {
    private static final Runnable VALID=()->{};
    private static void waitFor(java.util.function.BooleanSupplier condition)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
        while(!condition.getAsBoolean() && System.nanoTime()<end)Thread.sleep(5);
        assertThat(condition.getAsBoolean()).isTrue();
    }
    @Test void queueIsBoundedFifoAndDuplicateCloseCannotOversell()throws Exception{
        var gate=new ModelAdmission(true,1,2,3,2000);var owner=gate.acquire("owner",VALID);
        List<String> order=Collections.synchronizedList(new ArrayList<>());
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var first=pool.submit(()->{try(var lease=gate.acquire("one",VALID)){order.add("one");}});
            waitFor(()->gate.snapshot().get("queued").equals(1));
            var second=pool.submit(()->{try(var lease=gate.acquire("two",VALID)){order.add("two");}});
            waitFor(()->gate.snapshot().get("queued").equals(2));
            assertThatThrownBy(()->gate.acquire("three",VALID)).isInstanceOf(ApiException.class).hasMessage("model_capacity_full");
            owner.close();owner.close();first.get(3,TimeUnit.SECONDS);second.get(3,TimeUnit.SECONDS);
        }finally{owner.close();}
        assertThat(order).containsExactly("one","two");
        assertThat(gate.snapshot()).containsEntry("active",0).containsEntry("queued",0).containsEntry("active_peak",1).containsEntry("tracked_users",0).containsEntry("accepted",3L).containsEntry("completed",3L);
    }
    @Test void perUserIncludesWaitingAndDoesNotBlockOtherActors()throws Exception{
        var gate=new ModelAdmission(true,1,3,1,2000);var owner=gate.acquire("owner",VALID);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var waiting=pool.submit(()->{try(var lease=gate.acquire("employee",VALID)){}});
            waitFor(()->gate.snapshot().get("queued").equals(1));
            assertThatThrownBy(()->gate.acquire("employee",VALID)).hasMessage("model_user_limit");
            owner.close();waiting.get(3,TimeUnit.SECONDS);
        }finally{owner.close();}
        assertThat(gate.snapshot()).containsEntry("per_user_inflight_peak",1).containsEntry("tracked_users",0);
    }
    @Test void timeoutAndChangedExecutionRemoveWaitersWithoutLeakingBudget()throws Exception{
        var gate=new ModelAdmission(true,1,2,2,70);var owner=gate.acquire("owner",VALID);
        assertThatThrownBy(()->gate.acquire("timeout",VALID)).hasMessage("model_queue_timeout");
        AtomicInteger checks=new AtomicInteger();
        assertThatThrownBy(()->gate.acquire("cancelled",()->{if(checks.incrementAndGet()>1)throw new ApiException(409,"execution_cancelled");})).hasMessage("execution_cancelled");
        assertThat(gate.snapshot()).containsEntry("queued",0).containsEntry("tracked_users",1);
        owner.close();try(var lease=gate.acquire("next",VALID)){}
        assertThat(gate.snapshot()).containsEntry("active",0).containsEntry("tracked_users",0);
    }
    @Test void interruptionIsPreservedAndOtherUsersCanRecover()throws Exception{
        var gate=new ModelAdmission(true,1,2,2,2000);var owner=gate.acquire("owner",VALID);
        AtomicBoolean interrupted=new AtomicBoolean();AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread waiter=Thread.ofVirtual().start(()->{try(var lease=gate.acquire("waiter",VALID)){}catch(Throwable error){failure.set(error);interrupted.set(Thread.currentThread().isInterrupted());}});
        waitFor(()->gate.snapshot().get("queued").equals(1));waiter.interrupt();waiter.join(3000);
        assertThat(failure.get()).hasMessage("model_admission_interrupted");assertThat(interrupted).isTrue();
        assertThat(gate.snapshot()).containsEntry("queued",0).containsEntry("tracked_users",1);
        owner.close();try(var lease=gate.acquire("next",VALID)){}
    }
    @Test void invalidationWhileWaitingIsCheckedOutsideStateLock()throws Exception{
        var gate=new ModelAdmission(true,1,2,2,2000);var owner=gate.acquire("owner",VALID);
        AtomicBoolean current=new AtomicBoolean(true);AtomicInteger callbacks=new AtomicInteger();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var waiting=pool.submit(()->{try(var lease=gate.acquire("employee",()->{callbacks.incrementAndGet();gate.snapshot();if(!current.get())throw new ApiException(401,"session_expired");})){} });
            waitFor(()->gate.snapshot().get("queued").equals(1));current.set(false);
            assertThatThrownBy(()->waiting.get(2,TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class).cause().hasMessage("session_expired");
            assertThat(callbacks.get()).isGreaterThanOrEqualTo(3);
        }finally{owner.close();}
        assertThat(gate.snapshot()).containsEntry("queued",0).containsEntry("tracked_users",0);
    }
    @Test void disabledControlStillMeasuresConcurrencyAndChecksExecution(){
        var gate=new ModelAdmission(false,1,0,1,20);
        assertThatThrownBy(()->gate.acquire("denied",()->{throw new ApiException(403,"denied");})).hasMessage("denied");
        try(var a=gate.acquire("same",VALID);var b=gate.acquire("same",VALID)){
            assertThat(gate.snapshot()).containsEntry("active",2).containsEntry("active_peak",2);
        }
        assertThat(gate.snapshot()).containsEntry("active",0).containsEntry("tracked_users",0);
    }
    @Test void exceptionAfterAdmissionAlwaysReleases(){
        var gate=new ModelAdmission(true,1,0,1,20);
        assertThatThrownBy(()->{try(var lease=gate.acquire("employee",VALID)){throw new IllegalStateException("upstream_failed");}}).hasMessage("upstream_failed");
        try(var recovered=gate.acquire("employee",VALID)){assertThat(gate.snapshot()).containsEntry("active",1);}
        assertThat(gate.snapshot()).containsEntry("completed",2L);
    }
    @Test void invalidConfigurationCannotSilentlyBecomeUnlimited(){
        assertThatThrownBy(()->new ModelAdmission(true,0,16,3,15000)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ModelAdmission(true,8,-1,3,15000)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ModelAdmission(true,8,16,0,15000)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void concurrentCallersNeverExceedInstanceBudget()throws Exception{
        var gate=new ModelAdmission(true,4,80,1,2000);AtomicInteger running=new AtomicInteger(),peak=new AtomicInteger();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            List<Future<?>> calls=new ArrayList<>();
            for(int i=0;i<64;i++){
                String actor="isolated-employee-"+i;
                calls.add(pool.submit(()->{try(var lease=gate.acquire(actor,VALID)){
                    peak.accumulateAndGet(running.incrementAndGet(),Math::max);
                    try{Thread.sleep(5);}catch(InterruptedException e){throw new RuntimeException(e);}finally{running.decrementAndGet();}
                }}));
            }
            for(var call:calls)call.get(3,TimeUnit.SECONDS);
        }
        assertThat(peak.get()).isBetween(1,4);assertThat(gate.snapshot()).containsEntry("active",0).containsEntry("queued",0).containsEntry("tracked_users",0).containsEntry("completed",64L);
        assertThat(gate.snapshot().toString()).doesNotContain("isolated-employee");
    }
}
