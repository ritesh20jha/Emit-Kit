-- In-app notification feed (NTF-06). One row per user per source domain event. The unique index
-- on (source_event_id, user_id) makes a redelivered event a no-op. link is an app-relative path.
CREATE TABLE notifications (
  id              varchar(26)  PRIMARY KEY,
  user_id         varchar(26)  NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  org_id          varchar(26)  NOT NULL REFERENCES organizations(id) ON DELETE CASCADE,
  event           varchar(32)  NOT NULL CONSTRAINT notifications_event_check
                    CHECK (event IN ('RUN_FAILED','RUN_SUCCEEDED','PR_OPENED','RELEASE_TAGGED',
                                     'APPROVAL_REQUIRED','PUBLISH_FAILED','PUBLISH_SUCCEEDED')),
  source_event_id varchar(26)  NOT NULL,
  title           varchar(200) NOT NULL,
  body            varchar(1000) NOT NULL,
  link            varchar(500) NOT NULL,
  read_at         timestamptz,
  created_at      timestamptz  NOT NULL
);

CREATE UNIQUE INDEX notifications_event_user_uq ON notifications (source_event_id, user_id);
CREATE INDEX notifications_user_created_idx ON notifications (user_id, created_at DESC, id DESC);
