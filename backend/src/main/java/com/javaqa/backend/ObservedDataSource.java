package com.javaqa.backend;

import java.lang.reflect.*;
import java.sql.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.AbstractDataSource;

/** Transparent JDBC timing; driver exceptions and Spring transaction-bound connections survive. */
final class ObservedDataSource extends AbstractDataSource implements AutoCloseable {
    private final DataSource delegate;private final SqlTelemetry telemetry;
    ObservedDataSource(DataSource delegate,SqlTelemetry telemetry){this.delegate=delegate;this.telemetry=telemetry;}
    @Override public Connection getConnection()throws SQLException{return acquire(null,null,false);}
    @Override public Connection getConnection(String user,String password)throws SQLException{return acquire(user,password,true);}
    private Connection acquire(String user,String password,boolean credentials)throws SQLException{
        long start=telemetry.begin("connection.acquire");boolean failed=true;
        try{Connection connection=credentials?delegate.getConnection(user,password):delegate.getConnection();failed=false;return observe(connection);}
        finally{telemetry.end("connection.acquire",start,failed);}
    }
    private Connection observe(Connection connection){
        long held=telemetry.begin("connection.hold");AtomicBoolean closed=new AtomicBoolean();
        return (Connection)Proxy.newProxyInstance(Connection.class.getClassLoader(),new Class<?>[]{Connection.class},(proxy,method,args)->{
            if(method.getDeclaringClass()==Object.class)return objectMethod(proxy,method,args,"ObservedConnection");
            String name=method.getName();
            if(name.equals("close")){
                if(closed.compareAndSet(false,true)){boolean failed=true;try{Object result=call(connection,method,args);failed=false;return result;}finally{telemetry.end("connection.hold",held,failed);}}
                return null;
            }
            if(name.equals("commit") || name.equals("rollback"))return timed(connection,method,args,"transaction."+name);
            Object result=call(connection,method,args);
            if(result instanceof Statement statement && (name.equals("prepareStatement") || name.equals("prepareCall") || name.equals("createStatement"))){
                String category=args!=null && args.length>0 && args[0] instanceof String sql?SqlTelemetry.category(sql):null;
                Class<?> type=statement instanceof CallableStatement?CallableStatement.class:statement instanceof PreparedStatement?PreparedStatement.class:Statement.class;
                return Proxy.newProxyInstance(Statement.class.getClassLoader(),new Class<?>[]{type},(statementProxy,operation,parameters)->{
                    if(operation.getDeclaringClass()==Object.class)return objectMethod(statementProxy,operation,parameters,"ObservedStatement");
                    if(operation.getName().equals("getConnection"))return proxy;
                    if(operation.getName().startsWith("execute")){
                        String kind=category!=null?category:parameters!=null && parameters.length>0 && parameters[0] instanceof String sql?SqlTelemetry.category(sql):"other.other";
                        return timed(statement,operation,parameters,kind);
                    }
                    return call(statement,operation,parameters);
                });
            }
            return result;
        });
    }
    private Object timed(Object target,Method method,Object[] args,String category)throws Throwable{
        long start=telemetry.begin(category);boolean failed=true;
        try{Object result=call(target,method,args);failed=false;return result;}finally{telemetry.end(category,start,failed);}
    }
    private static Object call(Object target,Method method,Object[] args)throws Throwable{
        try{return method.invoke(target,args);}catch(InvocationTargetException error){throw error.getCause();}
    }
    private static Object objectMethod(Object proxy,Method method,Object[] args,String label){
        return switch(method.getName()){case "equals" -> proxy==args[0];case "hashCode" -> System.identityHashCode(proxy);default -> label;};
    }
    @Override public <T>T unwrap(Class<T> type)throws SQLException{return type.isInstance(this)?type.cast(this):delegate.unwrap(type);}
    @Override public boolean isWrapperFor(Class<?> type)throws SQLException{return type.isInstance(this)||delegate.isWrapperFor(type);}
    @Override public void close()throws Exception{if(delegate instanceof AutoCloseable closeable)closeable.close();}
}
