-- Platform admin flag (HLT-01, v2 §8). A platform operator is a user with is_platform_admin set.
-- The app never writes this column: it is set by hand, per docs/runbooks/platform-admin.md:
--   UPDATE users SET is_platform_admin = true WHERE login = '<login>';
-- New rows default to false.
ALTER TABLE users
    ADD COLUMN is_platform_admin boolean NOT NULL DEFAULT false;
