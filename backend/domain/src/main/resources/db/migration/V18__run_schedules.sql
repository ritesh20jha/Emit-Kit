CREATE TABLE run_schedules (
  id                varchar(26)  PRIMARY KEY,
  spec_source_id    varchar(26)  NOT NULL UNIQUE REFERENCES spec_sources (id) ON DELETE CASCADE,  -- SRC-02 can delete a source
  cron              varchar(128) NOT NULL,            -- always stored as 6 fields
  timezone          varchar(64)  NOT NULL,            -- IANA zone id, e.g. Europe/Berlin
  enabled           boolean      NOT NULL DEFAULT false,
  skip_if_unchanged boolean      NOT NULL DEFAULT true,
  last_fired_at     timestamptz,
  next_fire_at      timestamptz  NOT NULL,
  created_by        varchar(26)  NOT NULL REFERENCES users (id),
  created_at        timestamptz  NOT NULL DEFAULT now(),
  updated_at        timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX run_schedules_due_idx ON run_schedules (next_fire_at) WHERE enabled;
