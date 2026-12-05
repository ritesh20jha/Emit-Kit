-- Run model v2 (RUN-06): two more run triggers, the commit a run's spec was fetched at, and the PR
-- a preview run belongs to. Both new columns are nullable with no default, so existing rows keep
-- their values.
-- generation_runs is a busy table: the DROP/ADD CONSTRAINT below takes ACCESS EXCLUSIVE. A migration
-- that cannot get its locks within 10 s fails instead of queueing every run read and write behind it.
SET LOCAL lock_timeout = '10s';

ALTER TABLE generation_runs DROP CONSTRAINT generation_runs_trigger_check;
ALTER TABLE generation_runs ADD CONSTRAINT generation_runs_trigger_check
    CHECK (trigger IN ('MANUAL', 'WEBHOOK', 'RERUN', 'SCHEDULE', 'PR_PREVIEW'));
ALTER TABLE generation_runs ADD COLUMN source_ref varchar(64);
ALTER TABLE generation_runs ADD COLUMN preview_pr_number integer;
