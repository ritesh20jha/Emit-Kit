# Platform admins

A platform admin is a platform operator, not an organization admin. The flag is `users.is_platform_admin`. The app never writes it, so it is set and cleared by hand.

Run from the host against the Compose stack, the same way `feature-flags.md` runs its SQL. Look the user up by GitHub login.

```bash
cd deploy/compose
COMPOSE="docker compose -f docker-compose.prod.yml --env-file .env.prod"
```

Grant the flag:

```bash
$COMPOSE exec -T postgres sh -c 'exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
UPDATE users SET is_platform_admin = true WHERE login = '<login>';
SQL
```

Revoke the flag:

```bash
$COMPOSE exec -T postgres sh -c 'exec psql -X -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"' <<'SQL'
UPDATE users SET is_platform_admin = false WHERE login = '<login>';
SQL
```

New users start with the flag off.
