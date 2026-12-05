# Feature flags

Turning v2 features on and off, per organization or for everyone. Flags live in the `feature_flags` table and are read by the API and the worker. Commands are for bash, run from the host against the Compose stack, the same way `restore.md` runs its SQL. Postgres is not published, so `psql` runs inside the `postgres` container and reads `POSTGRES_USER` and `POSTGRES_DB` from there.

```bash
cd deploy/compose
COMPOSE="docker compose -f docker-compose.prod.yml --env-file .env.prod"
```

Statements with string literals go to `psql` on stdin, so the quotes need no escaping.

## The table

One row per flag. The key is the flag name (`dev.emitkit.common.flags.FeatureFlag`).

| Column | Meaning |
|---|---|
| `key` | The flag name, for example `ANALYTICS`. |
| `enabled` | `true` turns the flag on for every organization. |
| `org_allowlist` | A JSON array of organization ids. The flag is on for those organizations only. `NULL` means none. |
| `updated_at` | Set this with every change. |

A missing row is off. A flag that is off hides its feature, and the API answers 404.

## Who sees a flag

A flag is on for an organization when `enabled` is true, or when the organization is listed in `org_allowlist`. The organization checked is the one that owns the resource: the organization of the page or the project, run, SDK version or spec source the request acts on. A request with no organization (platform admin pages, a user's cross-organization feed) checks only the global switch.

On a route with `{orgId}` plus a child id, the flag is checked against the path org, so the controller must verify the child belongs to that org (it already does in v1 access checks).

## Turn a flag on for everyone

```bash
$COMPOSE exec -T postgres sh -c 'exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
UPDATE feature_flags SET enabled = true, updated_at = now() WHERE key = 'ANALYTICS';
SQL
```

## Allow one organization

This replaces any earlier allowlist for the flag. The global switch is not changed.

```bash
$COMPOSE exec -T postgres sh -c 'exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
UPDATE feature_flags SET org_allowlist = '["<orgId>"]'::jsonb, updated_at = now() WHERE key = 'ANALYTICS';
SQL
```

To allow more than one organization, list them all in the array: `'["<orgId1>", "<orgId2>"]'::jsonb`.

## Turn a flag off

Turning a flag off also clears its allowlist.

```bash
$COMPOSE exec -T postgres sh -c 'exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
UPDATE feature_flags SET enabled = false, org_allowlist = NULL, updated_at = now() WHERE key = 'ANALYTICS';
SQL
```

To remove only the allowlist and keep the global switch as it is, set `org_allowlist = NULL` alone.

## The 30 second delay

Each API and worker instance keeps a copy of the table for 30 seconds. A change takes effect within 30 seconds on every instance, not immediately. Users may need to reload the page to see the new state. Do not wait longer than that before concluding that a change failed.

## Check the current state

```bash
$COMPOSE exec -T postgres sh -c 'exec psql -X -U "$POSTGRES_USER" -d "$POSTGRES_DB" -c "SELECT key, enabled, org_allowlist, updated_at FROM feature_flags WHERE enabled OR org_allowlist IS NOT NULL ORDER BY key;"'
```

## Adding a flag

A new flag is a code change, not a database change. Append the value to the end of `FeatureFlag` (the order is part of the API), then ship a new Flyway migration that widens the CHECK on `feature_flags.key` and inserts the row. Do not add rows by hand. Until the row exists the flag is off, and an older instance that sees a key it does not know skips that row, so the migration and the code can roll out in either order.
