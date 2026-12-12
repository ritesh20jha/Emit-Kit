-- Daily rollup of generation runs per project (ANL-02, v2 §8). One row per project and UTC day,
-- written by AnalyticsRollupService. Only non-dry runs count; a day with none has no row.
-- Conventions as in V3__runs.sql.

-- Derived data, rebuilt by the rollup: deleting an org or project cascades to its rows.
CREATE TABLE run_daily_stats (
    org_id             varchar(26)  NOT NULL REFERENCES organizations (id) ON DELETE CASCADE,
    project_id         varchar(26)  NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    day                date         NOT NULL,
    status_counts      jsonb        NOT NULL DEFAULT '{}'::jsonb,
    p50_ms             bigint,
    p95_ms             bigint,
    step_p95           jsonb        NOT NULL DEFAULT '{}'::jsonb,
    breaking_count     int          NOT NULL DEFAULT 0,
    versions_released  int          NOT NULL DEFAULT 0,
    computed_at        timestamptz  NOT NULL,
    PRIMARY KEY (project_id, day)
);

CREATE INDEX run_daily_stats_org_day_idx ON run_daily_stats (org_id, day);
