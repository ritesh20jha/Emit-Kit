-- API tokens (TOK-01). The plaintext is shown once and never stored: token_hash is the SHA-256 hex
-- of the full token. prefix is not unique on purpose: TOK-02 looks up candidates by prefix and
-- compares hashes.

CREATE TABLE api_tokens (
    id           varchar(26)  PRIMARY KEY,
    org_id       varchar(26)  NOT NULL REFERENCES organizations (id),
    name         varchar(80)  NOT NULL,
    token_hash   varchar(64)  NOT NULL UNIQUE,
    prefix       varchar(8)   NOT NULL,   -- CHAR(8) in the spec; varchar with a check, see below
    scopes       jsonb        NOT NULL,
    created_by   varchar(26)  NOT NULL REFERENCES users (id),
    created_at   timestamptz  NOT NULL,
    last_used_at timestamptz,
    expires_at   timestamptz,
    revoked_at   timestamptz,
    CONSTRAINT api_tokens_scopes_check
        CHECK (jsonb_typeof(scopes) = 'array' AND jsonb_array_length(scopes) > 0),
    CONSTRAINT api_tokens_prefix_check CHECK (char_length(prefix) = 8)
);
CREATE INDEX api_tokens_prefix_idx ON api_tokens (prefix);
CREATE INDEX api_tokens_org_id_idx ON api_tokens (org_id);
