package com.javaqa.backend;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class RpcTelemetryTest {
    @Test void transportFailuresHaveBoundedCategoriesWithoutExceptionText(){
        assertThat(RpcTelemetry.io(new java.net.http.HttpTimeoutException("secret-query"))).isEqualTo("io_timeout");
        assertThat(RpcTelemetry.io(new java.net.ConnectException("secret-token"))).isEqualTo("io_connect");
        assertThat(RpcTelemetry.io(new java.io.IOException(new java.io.EOFException("private-source")))).isEqualTo("io_eof_or_reset");
        assertThat(RpcTelemetry.io(new org.apache.hc.core5.http.ConnectionClosedException("private-source"))).isEqualTo("io_eof_or_reset");
        assertThat(RpcTelemetry.io(new org.apache.hc.core5.http.NoHttpResponseException("private-source"))).isEqualTo("io_eof_or_reset");
        var telemetry=new RpcTelemetry();long first=telemetry.begin(),second=telemetry.begin();
        telemetry.end(first,"success");telemetry.end(second,"io_other");
        assertThat(telemetry.snapshot()).containsEntry("active",0).containsEntry("active_peak",2).containsEntry("calls",2L).containsEntry("completed",2L);
        assertThat(telemetry.snapshot().toString()).doesNotContain("secret","private-source");
    }
}
