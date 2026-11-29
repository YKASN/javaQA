package com.javaqa.backend;

import com.zaxxer.hikari.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

class SqlObservationTest {
    HikariDataSource pool(){var config=new HikariConfig();config.setJdbcUrl("jdbc:h2:mem:"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1");config.setMaximumPoolSize(3);return new HikariDataSource(config);}
    @SuppressWarnings("unchecked") Map<String,Object> category(SqlTelemetry telemetry,String name){return (Map<String,Object>)((Map<?,?>)telemetry.snapshot().get("categories")).get(name);}
    @Test void preparedStatementsTransactionsAndFailuresKeepOriginalSemantics()throws Exception{
        var telemetry=new SqlTelemetry();try(var source=new ObservedDataSource(pool(),telemetry)){
            var db=new JdbcTemplate(source);db.execute("CREATE TABLE app_users(id INT PRIMARY KEY, name VARCHAR(100))");
            var transaction=new TransactionTemplate(new DataSourceTransactionManager(source));
            transaction.executeWithoutResult(s->db.update("INSERT INTO app_users VALUES(?,?)",1,"private-employee"));
            transaction.executeWithoutResult(s->{db.update("UPDATE app_users SET name=? WHERE id=1","rolled-back");s.setRollbackOnly();});
            assertThat(db.queryForObject("SELECT name FROM app_users WHERE id=?",String.class,1)).isEqualTo("private-employee");
            assertThatThrownBy(()->db.update("INSERT INTO app_users VALUES(?,?)",1,"secret-token")).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
            assertThat(category(telemetry,"transaction.commit")).containsEntry("completed",1L);
            assertThat(category(telemetry,"transaction.rollback")).containsEntry("completed",1L);
            assertThat(category(telemetry,"insert.users")).containsEntry("completed",2L).containsEntry("failures",1L);
            assertThat(category(telemetry,"connection.hold")).containsEntry("active",0);
            assertThat(telemetry.snapshot().toString()).doesNotContain("private-employee","secret-token","INSERT INTO");
            assertThat(source.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections()).isZero();
        }
    }
    @Test void ordinaryBatchGeneratedKeysAndCloseAreCovered()throws Exception{
        var telemetry=new SqlTelemetry();try(var source=new ObservedDataSource(pool(),telemetry)){
            var connection=source.getConnection();assertThat(connection.equals(connection)).isTrue();
            try(var statement=connection.createStatement()){
                assertThat(statement.getConnection()).isSameAs(connection);
                statement.execute("CREATE TABLE app_messages(id BIGINT GENERATED ALWAYS AS IDENTITY, body VARCHAR(100))");
                statement.addBatch("INSERT INTO app_messages(body) VALUES('one')");statement.addBatch("INSERT INTO app_messages(body) VALUES('two')");
                assertThat(statement.executeBatch()).hasSize(2);
            }
            try(var statement=connection.prepareStatement("INSERT INTO app_messages(body) VALUES(?)",Statement.RETURN_GENERATED_KEYS)){
                statement.setString(1,"private-question");assertThat(statement.executeUpdate()).isEqualTo(1);
                try(var keys=statement.getGeneratedKeys()){assertThat(keys.next()).isTrue();}
                statement.addBatch();statement.setString(1,"second");statement.addBatch();assertThat(statement.executeLargeBatch()).hasSize(2);
                assertThat(statement.toString()).doesNotContain("private-question");
            }
            connection.close();connection.close();
            assertThat(category(telemetry,"connection.hold")).containsEntry("completed",1L).containsEntry("active",0);
            assertThat(category(telemetry,"insert.messages")).containsEntry("completed",2L);
            assertThat(category(telemetry,"other.other")).containsEntry("completed",1L);
        }
    }
    @Test void concurrentConnectionsDrainAndHistogramCountsMatch()throws Exception{
        var telemetry=new SqlTelemetry();try(var source=new ObservedDataSource(pool(),telemetry);var workers=Executors.newVirtualThreadPerTaskExecutor()){
            var tasks=new ArrayList<Future<?>>();
            for(int i=0;i<40;i++)tasks.add(workers.submit(()->assertThat(new JdbcTemplate(source).queryForObject("SELECT 1",Integer.class)).isEqualTo(1)));
            for(var task:tasks)task.get(10,TimeUnit.SECONDS);
            var count=category(telemetry,"select.other");assertThat(count).containsEntry("completed",40L).containsEntry("active",0).containsEntry("failures",0L);
            long total=((Map<?,?>)count.get("duration_bucket_us")).values().stream().mapToLong(v->((Number)v).longValue()).sum();assertThat(total).isEqualTo(40);
            assertThat(category(telemetry,"connection.hold")).containsEntry("active",0);
        }
    }
    @Test void failedConnectionAcquisitionDoesNotInventHeldConnections()throws Exception{
        var telemetry=new SqlTelemetry();var broken=new org.springframework.jdbc.datasource.AbstractDataSource(){
            @Override public Connection getConnection()throws SQLException{throw new SQLException("private-database-details");}
            @Override public Connection getConnection(String user,String password)throws SQLException{return getConnection();}
        };
        try(var source=new ObservedDataSource(broken,telemetry)){
            assertThatThrownBy(source::getConnection).isInstanceOf(SQLException.class).hasMessage("private-database-details");
            assertThat(category(telemetry,"connection.acquire")).containsEntry("failures",1L).containsEntry("active",0);
            assertThat(category(telemetry,"connection.hold")).isNull();
            assertThat(telemetry.snapshot().toString()).doesNotContain("private-database-details");
        }
    }
}
