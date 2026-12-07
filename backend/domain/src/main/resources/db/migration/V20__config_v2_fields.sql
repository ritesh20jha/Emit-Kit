-- Config v2 fields (CFG-01). Expand only: every column is nullable or defaulted, so v1 rows and v1
-- writers are unaffected.
ALTER TABLE project_configs
    ADD COLUMN go_module_path      varchar(255),
    ADD COLUMN nuget_package_id    varchar(255),
    ADD COLUMN kotlin_group_id     varchar(255),
    ADD COLUMN kotlin_artifact_id  varchar(255),
    ADD COLUMN generate_tests      boolean NOT NULL DEFAULT true,
    ADD COLUMN docs_site_base_path varchar(255);
