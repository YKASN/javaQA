package com.javaqa.backend;

import jakarta.servlet.http.HttpSession;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Request-scoped execution handles, never cached source authorization decisions. */
@Component
class ExecutionRegistry {
    record Lease(String actor,String chat,int revision,String token,HttpSession session,long expires,boolean exclusive,boolean sqlBusy) {}
    private final ConcurrentHashMap<String,Lease> executions=new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String,Long> deadlines=new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String,String> modes=new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String,Set<Runnable>> cancellations=new ConcurrentHashMap<>();
    private final Store store;
    private final org.springframework.session.SessionRepository<?> sessions;
    ExecutionRegistry(Store store){this.store=store;this.sessions=null;}
    @org.springframework.beans.factory.annotation.Autowired
    ExecutionRegistry(Store store,org.springframework.beans.factory.ObjectProvider<org.springframework.session.SessionRepository<?>> sessions){this.store=store;this.sessions=sessions.getIfAvailable();}
    void register(String id,String actor,String chat,int revision,String token,HttpSession session){
        executions.put(id,new Lease(actor,chat,revision,token,session,Json.now()+240000,true,true));
    }
    void registerRedisTurn(String id,String actor,String chat,int revision,String token,HttpSession session){
        executions.put(id,new Lease(actor,chat,revision,token,session,Json.now()+240000,true,false));
    }
    void registerProbe(String id,String actor,String chat,int revision,String token,HttpSession session){
        executions.put(id,new Lease(actor,chat,revision,token,session,Json.now()+60000,false,false));
    }
    void check(String id,String token,String actor) {
        Lease lease=id==null?null:executions.get(id);
        if(lease==null || token==null || !Json.equal(lease.token(),token) || !lease.actor().equals(actor) || Json.now()>lease.expires())throw new ApiException(409,"execution_expired");
        try {
            if(sessions!=null){
                org.springframework.session.Session current;
                try{current=sessions.findById(lease.session().getId());}catch(RuntimeException unavailable){throw new ApiException(503,"identity_store_unavailable");}
                if(current==null || current.isExpired() || !actor.equals(current.getAttribute("actorId")))throw new ApiException(401,"session_expired");
            }else if(!actor.equals(lease.session().getAttribute("actorId")))throw new ApiException(401,"session_expired");
        }
        catch(IllegalStateException error){throw new ApiException(401,"session_expired");}
        var chat=store.owned(actor,lease.chat());
        if((lease.sqlBusy() && !store.flag(chat,"busy")) || store.number(chat,"revision")!=lease.revision())throw new ApiException(409,"execution_cancelled");
    }
    void bindDeadline(String id,long deadline){deadlines.merge(id,deadline,Math::min);}
    void bindMode(String id,String mode){modes.putIfAbsent(id,mode);}
    String mode(String id){return modes.getOrDefault(id,"fast");}
    long deadline(String id,String token,String actor){check(id,token,actor);return Math.min(executions.get(id).expires(),deadlines.getOrDefault(id,Json.now()+180000));}
    boolean isProbe(String id){Lease lease=id==null?null:executions.get(id);return lease!=null && !lease.exclusive();}
    AutoCloseable onCancel(String id,String token,String actor,Runnable action){
        check(id,token,actor);
        cancellations.compute(id,(key,set)->{if(set==null)set=ConcurrentHashMap.newKeySet();set.add(action);return set;});
        try{check(id,token,actor);}catch(RuntimeException revoked){action.run();removeCancellation(id,action);throw revoked;}
        return ()->removeCancellation(id,action);
    }
    private void removeCancellation(String id,Runnable action){cancellations.computeIfPresent(id,(key,set)->{set.remove(action);return set.isEmpty()?null:set;});}
    private void signal(String id){var actions=cancellations.get(id);if(actions!=null)for(var action:actions)try{action.run();}catch(RuntimeException ignored){}}
    void cancelChat(String actor,String chat){executions.forEach((id,lease)->{if(lease.actor().equals(actor) && lease.chat().equals(chat))signal(id);});}
    void cancelSession(HttpSession session){executions.forEach((id,lease)->{if(lease.session()==session || lease.session().getId().equals(session.getId()))signal(id);});}
    void release(String id){executions.remove(id);signal(id);cancellations.remove(id);deadlines.remove(id);modes.remove(id);}
}
