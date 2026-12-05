-- Feature flags (FLAG-01). One row per dev.emitkit.common.flags.FeatureFlag value. A row is on for
-- every organization when enabled, and for the organizations listed in org_allowlist (a JSON array
-- of organization ids) otherwise. A new flag needs a migration that widens the CHECK and inserts
-- its row.
CREATE TABLE feature_flags (
    key           varchar(64) PRIMARY KEY CONSTRAINT feature_flags_key_check
                    CHECK (key IN ('MULTI_SPEC', 'SPEC_URL', 'API_TOKENS', 'INVITES', 'AUDIT_LOG',
                                   'NOTIFICATIONS', 'IN_APP_FEED', 'SCHEDULES', 'PR_PREVIEWS',
                                   'SDK_GO', 'SDK_CSHARP', 'SDK_KOTLIN', 'OUTPUT_POSTMAN',
                                   'OUTPUT_MOCK', 'OUTPUT_REACT_QUERY', 'OUTPUT_DOCS_SITE',
                                   'SDK_TESTS', 'TEMPLATE_OVERRIDES', 'DIRECT_PUBLISH',
                                   'ANALYTICS', 'OPS_HEALTH')),
    enabled       boolean     NOT NULL DEFAULT false,
    org_allowlist jsonb       CONSTRAINT feature_flags_allowlist_check
                    CHECK (org_allowlist IS NULL OR jsonb_typeof(org_allowlist) = 'array'),
    updated_at    timestamptz NOT NULL DEFAULT now()
);

INSERT INTO feature_flags (key) VALUES
    ('MULTI_SPEC'), ('SPEC_URL'), ('API_TOKENS'), ('INVITES'), ('AUDIT_LOG'),
    ('NOTIFICATIONS'), ('IN_APP_FEED'), ('SCHEDULES'), ('PR_PREVIEWS'),
    ('SDK_GO'), ('SDK_CSHARP'), ('SDK_KOTLIN'), ('OUTPUT_POSTMAN'),
    ('OUTPUT_MOCK'), ('OUTPUT_REACT_QUERY'), ('OUTPUT_DOCS_SITE'),
    ('SDK_TESTS'), ('TEMPLATE_OVERRIDES'), ('DIRECT_PUBLISH'),
    ('ANALYTICS'), ('OPS_HEALTH');
