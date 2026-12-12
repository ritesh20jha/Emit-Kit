CREATE TABLE publish_credentials (
  id            varchar(26)  PRIMARY KEY,
  org_id        varchar(26)  NOT NULL REFERENCES organizations (id),
  registry      varchar(20)  NOT NULL CHECK (registry IN ('NPM','PYPI','MAVEN_CENTRAL')),
  name          varchar(100) NOT NULL,
  secret_enc    text         NOT NULL,
  metadata      jsonb        NOT NULL DEFAULT '{}'::jsonb,
  created_by    varchar(26)  NOT NULL REFERENCES users (id),
  created_at    timestamptz  NOT NULL,
  rotated_at    timestamptz,
  UNIQUE (org_id, name)
);
CREATE TABLE project_publish_targets (
  id              varchar(26) PRIMARY KEY,
  project_id      varchar(26) NOT NULL REFERENCES projects (id),
  spec_source_id  varchar(26) NOT NULL REFERENCES spec_sources (id) ON DELETE CASCADE,
  generator       varchar(20) NOT NULL CHECK (generator IN ('TYPESCRIPT','PYTHON','JAVA','KOTLIN')),
  credential_id   varchar(26) NOT NULL REFERENCES publish_credentials (id),
  mode            varchar(20) NOT NULL CHECK (mode IN ('ON_MERGE','MANUAL')),
  enabled         boolean     NOT NULL DEFAULT true,
  UNIQUE (spec_source_id, generator)
);
CREATE TABLE publish_jobs (
  id            varchar(26)  PRIMARY KEY,
  run_id        varchar(26)  NOT NULL REFERENCES generation_runs (id) ON DELETE CASCADE,
  target_id     varchar(26)  NOT NULL REFERENCES project_publish_targets (id) ON DELETE CASCADE,
  status        varchar(20)  NOT NULL CHECK (status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED','SKIPPED')),
  registry_url  text,
  log_ref       text,
  created_at    timestamptz  NOT NULL,
  finished_at   timestamptz
);
-- Re-publish rule: at most one ACTIVE job per (run, target). A new job for the same pair is allowed
-- once the earlier one is SUCCEEDED, FAILED or SKIPPED. PUB-07 relies on this index.
CREATE UNIQUE INDEX publish_jobs_active_uq ON publish_jobs (run_id, target_id) WHERE status IN ('QUEUED','RUNNING');
CREATE INDEX publish_jobs_run_idx ON publish_jobs (run_id);
CREATE INDEX publish_jobs_target_idx ON publish_jobs (target_id, created_at DESC);
