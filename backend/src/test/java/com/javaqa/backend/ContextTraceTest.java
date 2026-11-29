package com.javaqa.backend;

import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ContextTraceTest {
    @Test void diagnosticsAreDisabledIsolatedAndClearedAfterFailure()throws Exception{
        ContextTrace.clear();assertThat(ContextTrace.measure("inactive",()->7)).isEqualTo(7);assertThat(ContextTrace.snapshot()).isEmpty();
        ContextTrace.begin();
        try{
            assertThatThrownBy(()->ContextTrace.measure("failed",()->{throw new IllegalStateException();})).isInstanceOf(IllegalStateException.class);
            assertThat(ContextTrace.snapshot()).containsKey("failed");
            assertThat(ContextTrace.counts()).containsEntry("failed",1L);
            assertThat(ContextTrace.id()).isNotBlank();ContextTrace.phase("context");assertThat(ContextTrace.phase()).isEqualTo("context");
            try(var worker=Executors.newSingleThreadExecutor()){assertThat(worker.submit(ContextTrace::snapshot).get()).isEmpty();}
        }finally{ContextTrace.clear();}
        assertThat(ContextTrace.snapshot()).isEmpty();
        assertThat(ContextTrace.counts()).isEmpty();assertThat(ContextTrace.id()).isNull();assertThat(ContextTrace.phase()).isNull();
    }
}
