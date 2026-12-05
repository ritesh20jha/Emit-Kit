-- Run model v2 (RUN-06): two more run triggers, the commit a run's spec was fetched at, and the PR
-- a preview run belongs to. Both new columns are nullable with no default, so existing rows keep
-- their values.

ALTER TABLE generation_runs DROP CONSTRAINT generation_runs_trigger_check;
ALTER TABLE generation_runs ADD CONSTRAINT generation_runs_trigger_check
    CHECK (trigger IN ('MANUAL', 'WEBHOOK', 'RERUN', 'SCHEDULE', 'PR_PREVIEW'));
ALTER TABLE generation_runs ADD COLUMN source_ref varchar(64);
ALTER TABLE generation_runs ADD COLUMN preview_pr_number integer;
