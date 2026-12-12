-- Notification channels, event rules and per-user project email mutes (NTF-03).
-- target_enc is a SecretCipher ciphertext bound to notification_channels:target_enc:{id}.
CREATE TABLE notification_channels (
    id             varchar(26)  PRIMARY KEY,
    org_id         varchar(26)  NOT NULL REFERENCES organizations (id),
    kind           varchar(16)  NOT NULL CONSTRAINT notification_channels_kind_check
                       CHECK (kind IN ('EMAIL', 'SLACK', 'DISCORD')),
    name           varchar(255) NOT NULL,
    target_enc     text         NOT NULL,
    enabled        boolean      NOT NULL DEFAULT true,
    last_error     varchar(1000),
    last_error_at  timestamptz,
    created_by     varchar(26)  NOT NULL REFERENCES users (id),
    created_at     timestamptz  NOT NULL,
    updated_at     timestamptz  NOT NULL
);
CREATE INDEX notification_channels_org_idx ON notification_channels (org_id);

CREATE TABLE notification_rules (
    id          varchar(26)  PRIMARY KEY,
    org_id      varchar(26)  NOT NULL REFERENCES organizations (id),
    project_id  varchar(26)  REFERENCES projects (id),              -- NULL = all projects
    event       varchar(32)  NOT NULL CONSTRAINT notification_rules_event_check
                    CHECK (event IN ('RUN_FAILED', 'RUN_SUCCEEDED', 'PR_OPENED', 'RELEASE_TAGGED',
                                     'APPROVAL_REQUIRED', 'PUBLISH_FAILED', 'PUBLISH_SUCCEEDED')),
    channel_id  varchar(26)  NOT NULL REFERENCES notification_channels (id) ON DELETE CASCADE
);
CREATE UNIQUE INDEX notification_rules_unique_idx
    ON notification_rules (org_id, event, channel_id, COALESCE(project_id, ''));
CREATE INDEX notification_rules_org_idx ON notification_rules (org_id);

CREATE TABLE notification_mutes (
    user_id     varchar(26) NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    project_id  varchar(26) NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, project_id)
);
