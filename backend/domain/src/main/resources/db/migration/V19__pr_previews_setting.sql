-- PR previews setting (PRV-01). Expand only: the new column has a default, so v1 rows and v1
-- writers are unaffected.
-- projects is read on every request: the ADD COLUMN takes ACCESS EXCLUSIVE. A migration that cannot
-- get its lock within 10 s fails instead of queueing every project read and write behind it.
SET LOCAL lock_timeout = '10s';

ALTER TABLE projects
  ADD COLUMN pr_previews varchar(3) NOT NULL DEFAULT 'OFF'
  CONSTRAINT projects_pr_previews_check CHECK (pr_previews IN ('OFF', 'ON'));
