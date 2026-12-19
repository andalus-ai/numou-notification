ALTER TABLE notification_fanout_request
    ADD COLUMN route_resolved BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN resolved_provider_codes VARCHAR(40)[] NOT NULL DEFAULT '{}';

ALTER TABLE notification_fanout_request
    ADD CONSTRAINT notification_fanout_request_route_snapshot CHECK (
        (route_resolved = FALSE AND policy_version = '' AND cardinality(resolved_provider_codes) = 0)
        OR (route_resolved = TRUE AND length(btrim(policy_version)) > 0
            AND cardinality(resolved_provider_codes) <= 16)
    );
