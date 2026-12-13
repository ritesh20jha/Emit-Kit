CREATE TABLE org_invites (
    id           varchar(26)  PRIMARY KEY,
    org_id       varchar(26)  NOT NULL REFERENCES organizations (id),
    email        varchar(255) NOT NULL,
    role         varchar(16)  NOT NULL CONSTRAINT org_invites_role_check
                     CHECK (role IN ('ADMIN', 'EDITOR', 'VIEWER')),
    token_hash   varchar(64)  NOT NULL UNIQUE,
    token_enc    text,                                  -- NULL once accepted
    invited_by   varchar(26)  NOT NULL REFERENCES users (id),
    created_at   timestamptz  NOT NULL,
    expires_at   timestamptz  NOT NULL,
    accepted_at  timestamptz,
    accepted_by  varchar(26)  REFERENCES users (id)
);
CREATE INDEX org_invites_org_id_idx ON org_invites (org_id, created_at DESC);
