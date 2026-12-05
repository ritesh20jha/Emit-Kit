-- Per-step timings of generation runs. An addition to v1 §4 (v2 §8). One row per run and step,
-- holding the latest attempt: a retried step overwrites its row. A step the run passed without
-- running, because its output was already saved, is written as SKIPPED with started_at =
-- finished_at; steps a run never reaches have no row. A row can stay RUNNING after its run has
-- ended (parked then rejected or cancelled, retries exhausted, internal error, crash), so check
-- the run's status before reading RUNNING as in progress. Conventions as in V3__runs.sql.

CREATE TABLE generation_run_steps (
    run_id       varchar(26)  NOT NULL REFERENCES generation_runs (id),
    step         varchar(32)  NOT NULL CONSTRAINT generation_run_steps_step_check
                     CHECK (step IN ('FETCH_SPEC', 'PARSE_SPEC', 'LINT_SPEC', 'DIFF_SPEC',
                                     'CALC_VERSION', 'BREAKING_GATE', 'RUN_GENERATORS',
                                     'SYNTAX_CHECK', 'PACKAGE_ARTIFACT', 'COMMIT_OUTPUT',
                                     'FINALIZE')),
    status       varchar(16)  NOT NULL CONSTRAINT generation_run_steps_status_check
                     CHECK (status IN ('RUNNING', 'SUCCESS', 'FAILED', 'SKIPPED', 'CANCELLED')),
    started_at   timestamptz  NOT NULL,
    finished_at  timestamptz,
    PRIMARY KEY (run_id, step)
);
