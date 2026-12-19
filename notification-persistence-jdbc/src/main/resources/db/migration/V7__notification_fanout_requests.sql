CREATE TABLE notification_fanout_request (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL,
    recipient_id UUID NOT NULL,
    notification_id UUID NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'IN_FLIGHT', 'RETRY_WAIT', 'COMPLETED', 'DEAD')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    created_at TIMESTAMPTZ NOT NULL,
    next_attempt_at TIMESTAMPTZ NOT NULL,
    lease_token UUID NULL,
    lease_until TIMESTAMPTZ NULL,
    policy_version VARCHAR(120) NOT NULL DEFAULT '',
    last_failure_code VARCHAR(120) NOT NULL DEFAULT '',
    CONSTRAINT notification_fanout_request_notification_scope
        FOREIGN KEY (notification_id, tenant_id, recipient_id)
        REFERENCES notification_inbox (id, tenant_id, recipient_id),
    CONSTRAINT notification_fanout_request_unique UNIQUE (tenant_id, notification_id),
    CONSTRAINT notification_fanout_request_lease_state CHECK (
        (status = 'IN_FLIGHT' AND lease_token IS NOT NULL AND lease_until IS NOT NULL)
        OR (status <> 'IN_FLIGHT' AND lease_token IS NULL AND lease_until IS NULL)
    ),
    CONSTRAINT notification_fanout_request_times CHECK (
        next_attempt_at >= created_at AND (lease_until IS NULL OR lease_until > created_at)
    )
);

CREATE INDEX notification_fanout_request_due
    ON notification_fanout_request (next_attempt_at, created_at, id)
    WHERE status IN ('PENDING', 'RETRY_WAIT');

CREATE INDEX notification_fanout_request_expired_lease
    ON notification_fanout_request (lease_until, created_at, id)
    WHERE status = 'IN_FLIGHT';
