-- Spec sources: one or more API specs per project (spec v2 §3). Expand-only: projects.spec_path stays
-- (nullable from here on; SRC-10 drops it). Conventions as in V3__runs.sql.
-- A migration that cannot get its locks within 10 s fails (and the api-app start with it) instead of
-- queueing every request behind it. Retry the deploy in a quieter moment.
SET LOCAL lock_timeout = '10s';

CREATE TABLE spec_sources (
    id                  varchar(26)  PRIMARY KEY,
    project_id          varchar(26)  NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    name                varchar(255) NOT NULL,
    slug                varchar(40)  NOT NULL CONSTRAINT spec_sources_slug_check
                            CHECK (slug ~ '^[a-z0-9][a-z0-9-]{0,39}$'),
    kind                varchar(16)  NOT NULL CONSTRAINT spec_sources_kind_check
                            CHECK (kind IN ('REPO_FILE', 'URL')),
    spec_path           varchar(255),
    url                 varchar(2048),
    url_auth_header_enc text,
    package_suffix      varchar(30)  CONSTRAINT spec_sources_package_suffix_check
                            CHECK (package_suffix IS NULL OR package_suffix ~ '^[a-z0-9-]{1,30}$'),
    created_at          timestamptz  NOT NULL,
    CONSTRAINT spec_sources_project_slug_key UNIQUE (project_id, slug),
    CONSTRAINT spec_sources_kind_fields_check CHECK (
        (kind = 'REPO_FILE' AND spec_path IS NOT NULL AND url IS NULL AND url_auth_header_enc IS NULL)
        OR (kind = 'URL' AND url IS NOT NULL AND spec_path IS NULL))
);

-- Expand half of the SRC-10 contract step: code may stop writing the column before it is dropped.
ALTER TABLE projects ALTER COLUMN spec_path DROP NOT NULL;

-- Every new project gets its default source, so v1 code paths need not create it. A project written
-- without a spec path (SRC-10 code) creates its default source itself.
-- Default source id: '0' + 25 md5 hex chars; the leading 0 keeps it in ULID range (plan: Id rule).
CREATE FUNCTION emitkit_create_default_spec_source() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.spec_path IS NULL THEN
        RETURN NULL;
    END IF;
    INSERT INTO spec_sources (id, project_id, name, slug, kind, spec_path, created_at)
    VALUES ('0' || upper(substr(md5(NEW.id || ':default'), 1, 25)), NEW.id, 'Default', 'default',
            'REPO_FILE', NEW.spec_path, NEW.created_at)
    ON CONFLICT (project_id, slug) DO NOTHING;
    RETURN NULL;
END;
$$;
CREATE TRIGGER projects_default_spec_source AFTER INSERT ON projects
    FOR EACH ROW EXECUTE FUNCTION emitkit_create_default_spec_source();

-- Backfill: one default source per project. Soft-deleted projects are included, since their runs stay.
INSERT INTO spec_sources (id, project_id, name, slug, kind, spec_path, created_at)
SELECT '0' || upper(substr(md5(p.id || ':default'), 1, 25)), p.id, 'Default', 'default', 'REPO_FILE',
       p.spec_path, p.created_at
FROM projects p
ON CONFLICT (project_id, slug) DO NOTHING;

ALTER TABLE generation_runs ADD COLUMN spec_source_id varchar(26) REFERENCES spec_sources (id);
ALTER TABLE spec_snapshots  ADD COLUMN spec_source_id varchar(26) REFERENCES spec_sources (id);
ALTER TABLE sdk_versions    ADD COLUMN spec_source_id varchar(26) REFERENCES spec_sources (id);

-- Fill a NULL source on insert, so v1 code and v1 tests keep inserting without one. Created before
-- the backfill UPDATEs, so no row inserted after this point can be left NULL.
CREATE FUNCTION emitkit_fill_spec_source_id() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.spec_source_id IS NULL THEN
        SELECT s.id INTO NEW.spec_source_id FROM spec_sources s
        WHERE s.project_id = NEW.project_id AND s.slug = 'default';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER generation_runs_fill_spec_source BEFORE INSERT ON generation_runs
    FOR EACH ROW EXECUTE FUNCTION emitkit_fill_spec_source_id();
CREATE TRIGGER spec_snapshots_fill_spec_source BEFORE INSERT ON spec_snapshots
    FOR EACH ROW EXECUTE FUNCTION emitkit_fill_spec_source_id();
CREATE TRIGGER sdk_versions_fill_spec_source BEFORE INSERT ON sdk_versions
    FOR EACH ROW EXECUTE FUNCTION emitkit_fill_spec_source_id();

-- One UPDATE per table. At current scale this is fine (each table is locked by its ADD COLUMN
-- anyway); for a table of millions of rows, batch the UPDATE by id range in a separate migration.
UPDATE generation_runs r SET spec_source_id = s.id
FROM spec_sources s WHERE s.project_id = r.project_id AND s.slug = 'default';
UPDATE spec_snapshots t SET spec_source_id = s.id
FROM spec_sources s WHERE s.project_id = t.project_id AND s.slug = 'default';
UPDATE sdk_versions v SET spec_source_id = s.id
FROM spec_sources s WHERE s.project_id = v.project_id AND s.slug = 'default';

ALTER TABLE generation_runs ALTER COLUMN spec_source_id SET NOT NULL;
ALTER TABLE spec_snapshots  ALTER COLUMN spec_source_id SET NOT NULL;
ALTER TABLE sdk_versions    ALTER COLUMN spec_source_id SET NOT NULL;

ALTER TABLE spec_snapshots DROP CONSTRAINT spec_snapshots_project_id_content_hash_key;
ALTER TABLE spec_snapshots ADD CONSTRAINT spec_snapshots_source_content_hash_key
    UNIQUE (spec_source_id, content_hash);
ALTER TABLE sdk_versions DROP CONSTRAINT sdk_versions_project_id_version_key;
ALTER TABLE sdk_versions ADD CONSTRAINT sdk_versions_source_version_key
    UNIQUE (spec_source_id, version);

CREATE INDEX generation_runs_source_created_idx ON generation_runs (spec_source_id, created_at DESC);
CREATE INDEX sdk_versions_source_created_idx ON sdk_versions (spec_source_id, created_at DESC);
