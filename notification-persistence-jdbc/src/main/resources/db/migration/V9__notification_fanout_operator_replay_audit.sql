CREATE INDEX notification_fanout_request_dead_page
    ON notification_fanout_request (tenant_id, created_at DESC, id DESC)
    WHERE status = 'DEAD';

ALTER TABLE notification_fanout_request
    ADD CONSTRAINT notification_fanout_request_tenant_id_unique UNIQUE (tenant_id, id);

CREATE TABLE notification_fanout_replay_audit (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    request_id UUID NOT NULL,
    operation_id UUID NOT NULL,
    actor_id UUID NOT NULL,
    action VARCHAR(40) NOT NULL CHECK (action = 'REPLAY_PRESERVE_ROUTE'),
    reason VARCHAR(500) NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 500),
    previous_attempt_count INTEGER NOT NULL CHECK (previous_attempt_count >= 0),
    previous_failure_code VARCHAR(120) NOT NULL DEFAULT '',
    previous_route_resolved BOOLEAN NOT NULL,
    previous_policy_version VARCHAR(120) NOT NULL DEFAULT '',
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT notification_fanout_replay_audit_operation_unique UNIQUE (tenant_id, operation_id),
    CONSTRAINT notification_fanout_replay_audit_request_scope
        FOREIGN KEY (tenant_id, request_id)
        REFERENCES notification_fanout_request (tenant_id, id)
);

CREATE INDEX notification_fanout_replay_audit_request
    ON notification_fanout_replay_audit (tenant_id, request_id, created_at DESC);
