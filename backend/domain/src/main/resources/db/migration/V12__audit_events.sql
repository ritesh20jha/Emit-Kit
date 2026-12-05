-- Audit log: one row per audited action (AUD-01). org_id NULL is platform scope (HLT-03).
-- Append-only: UPDATE, DELETE and TRUNCATE are refused by trigger, for every role. Retention runs
-- through audit_events_purge(), which is the only path that deletes rows.

CREATE TABLE audit_events (
    id          varchar(26)  PRIMARY KEY,
    org_id      varchar(26),   -- NULL = platform scope (HLT-03). No FK: audit rows outlive their org.
    actor_type  varchar(16)  NOT NULL CONSTRAINT audit_events_actor_type_check
                    CHECK (actor_type IN ('USER', 'TOKEN', 'SYSTEM', 'WEBHOOK')),
    actor_id    varchar(255),
    action      varchar(64)  NOT NULL,
    target_type varchar(64),
    target_id   varchar(255),
    metadata    jsonb        NOT NULL DEFAULT '{}'::jsonb,
    ip          varchar(45),
    user_agent  varchar(512),
    created_at  timestamptz  NOT NULL
);
CREATE INDEX audit_events_org_created_idx ON audit_events (org_id, created_at DESC);

-- Append-only guard: UPDATE, DELETE and TRUNCATE are refused for every role, the table owner
-- included. It is enforced by this trigger alone while the app connects as the table owner. A
-- non-owner app DB role is an ops follow-up; until it ships, the owner can still drop the trigger.
CREATE FUNCTION audit_events_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  -- Any session can set this GUC, so the guard stops application bugs, not a hostile connection.
  -- The follow-up's REVOKE DELETE closes that gap. audit_events_purge() sets it, for its own
  -- transaction only.
  IF TG_OP = 'DELETE' AND current_setting('emitkit.audit_purge', true) = 'on' THEN
    RETURN OLD;
  END IF;
  RAISE EXCEPTION 'audit_events is append-only (% refused)', TG_OP USING ERRCODE = '42501';
END $$;
CREATE TRIGGER audit_events_no_update_delete BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION audit_events_guard();
CREATE TRIGGER audit_events_no_truncate BEFORE TRUNCATE ON audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION audit_events_guard();

-- Retention goes through this function. It takes no cutoff, so a caller cannot purge recent rows.
CREATE FUNCTION audit_events_purge() RETURNS bigint LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = public, pg_temp AS $$
DECLARE purged bigint;
BEGIN
  PERFORM set_config('emitkit.audit_purge', 'on', true);          -- true = this transaction only
  WITH deleted AS (DELETE FROM audit_events WHERE created_at < now() - interval '365 days' RETURNING 1)
  SELECT count(*) INTO purged FROM deleted;
  PERFORM set_config('emitkit.audit_purge', 'off', true);
  RETURN purged;
END $$;
REVOKE ALL ON FUNCTION audit_events_purge() FROM PUBLIC;
