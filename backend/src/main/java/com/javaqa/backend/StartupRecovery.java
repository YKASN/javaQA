package com.javaqa.backend;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** Process-local execution/session handles do not survive restart. Recover only this Java database. */
@Component
class StartupRecovery implements ApplicationRunner {
    private final Store store;
    StartupRecovery(Store store){this.store=store;}
    @Override public void run(ApplicationArguments arguments){
        store.db.update("UPDATE app_chats SET busy=FALSE,revision=revision+1 WHERE busy=TRUE");
        store.db.update("UPDATE app_attachments SET status='failed',error_code='parser_interrupted' WHERE status='parsing' AND deleted=FALSE");
    }
}
