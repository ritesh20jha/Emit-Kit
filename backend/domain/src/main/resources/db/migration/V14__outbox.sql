CREATE TABLE outbox_events (
    id           varchar(26)  PRIMARY KEY,
    type         varchar(32)  NOT NULL CONSTRAINT outbox_events_type_check
                     CHECK (type IN ('RunFinished', 'ApprovalRequested', 'PrOpened',
                                     'ReleaseTagged', 'PublishFinished', 'InviteCreated',
                                     'TestNotification')),
    org_id       varchar(26)  NOT NULL REFERENCES organizations (id),
    payload      jsonb        NOT NULL,
    created_at   timestamptz  NOT NULL,
    published_at timestamptz,
    attempts     int          NOT NULL DEFAULT 0
);
CREATE INDEX outbox_events_unpublished_idx ON outbox_events (created_at, id) WHERE published_at IS NULL;
CREATE INDEX outbox_events_published_at_idx ON outbox_events (published_at) WHERE published_at IS NOT NULL;
