ALTER TABLE app_chat_events ADD COLUMN projected BOOLEAN NOT NULL DEFAULT FALSE;
CREATE INDEX app_chat_event_pending ON app_chat_events(projected,committed_at);
UPDATE app_chat_events SET projected=TRUE WHERE EXISTS(SELECT 1 FROM app_chat_history_inbox i WHERE i.event_id=app_chat_events.event_id);
