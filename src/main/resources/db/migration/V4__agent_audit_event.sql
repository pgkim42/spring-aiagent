CREATE TABLE agent_audit_event (
    id bigserial PRIMARY KEY,
    run_id varchar(200) NOT NULL,
    path varchar(500),
    event_type varchar(40) NOT NULL,
    name varchar(200),
    detail jsonb,
    prompt_tokens int,
    completion_tokens int,
    occurred_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_agent_audit_event_run_id ON agent_audit_event (run_id);
