/**
 * A key for one spec source. The source id goes in as a trailing object, so it cannot collide with a literal segment
 * such as `current`, and a prefix key such as qk.projects.spec(id) still matches every source.
 */
function forSource(key: readonly unknown[], sourceId?: string): unknown[] {
  return sourceId ? [...key, { source: sourceId }] : [...key];
}

/** Query-key factory. Mutations invalidate these exact keys, so every key comes from here. */
export const qk = {
  me: ["me"],
  vcsQuota: ["me", "vcs-quota"],
  /** The flags on for one org. Under qk.me, so invalidating qk.me refreshes it too. */
  features: (orgId: string) => ["me", "features", orgId],
  /** The caller's notification feed: the first page and the unread count. Under qk.me, so a sign-out clears it too. */
  feed: ["me", "notifications"],
  orgs: {
    all: ["orgs"],
    one: (id: string) => ["orgs", id],
    members: (id: string) => ["orgs", id, "members"],
    /** The org's API tokens. */
    tokens: (orgId: string) => ["orgs", orgId, "tokens"],
    /** The revokes of the org's tokens. A mutation key, so the list can find the rows to hide. */
    tokenRevokes: (orgId: string) => ["orgs", orgId, "tokens", "revoke"],
    /** The pending invites of one org. */
    invites: (id: string) => ["orgs", id, "invites"],
    /** Every loaded page of audit rows for these filters. The filters are the key, so each view caches on its own; the cursor is not. */
    audit: (orgId: string, filters: Record<string, unknown>) => ["orgs", orgId, "audit", filters],
  },
  /** The org's notification channels and rules. Rules cascade with their channel, so a channel change refreshes both. */
  notifications: {
    channels: (orgId: string) => ["orgs", orgId, "notification-channels"],
    rules: (orgId: string) => ["orgs", orgId, "notification-rules"],
  },
  vcsRepos: (orgId: string, q: string) => ["orgs", orgId, "vcs-repos", q],
  specCheck: (orgId: string, repo: string, path: string, branch: string) => [
    "orgs",
    orgId,
    "vcs-repos",
    repo,
    "spec-check",
    path,
    branch,
  ],
  projects: {
    forOrg: (orgId: string) => ["orgs", orgId, "projects"],
    list: (orgId: string, q: Record<string, unknown> = {}) => ["orgs", orgId, "projects", q],
    /** Every project of the org, for a picker. Under forOrg, so invalidating forOrg refreshes it. */
    options: (orgId: string) => ["orgs", orgId, "projects", "options"],
    one: (id: string) => ["projects", id],
    config: (id: string) => ["projects", id, "config"],
    /** One source's spec. Without a source id, the default source's (the v1 key). */
    spec: (id: string, sourceId?: string) => forSource(["projects", id, "spec"], sourceId),
    /** The server's spec as of a conflicting sha. Under the spec key, so a save invalidates it too. */
    currentSpec: (id: string, sha: string, sourceId?: string) =>
      forSource(["projects", id, "spec", "current", sha], sourceId),
    snapshots: (id: string, sourceId?: string) => forSource(["projects", id, "spec", "snapshots"], sourceId),
    specDiff: (id: string, from: string, to: string, sourceId?: string) =>
      forSource(["projects", id, "spec", "diff", from, to], sourceId),
    /** The project's spec sources. SRC-09 uses the same key. */
    specSources: (id: string) => ["projects", id, "spec-sources"],
  },
  /** One source's run and version counts, read before its removal. Keyed by the source, not the project. */
  specSourceUsage: (sourceId: string) => ["spec-sources", sourceId, "usage"],
  runs: {
    list: (projectId: string, filters: Record<string, unknown> = {}) => ["projects", projectId, "runs", filters],
    one: (id: string) => ["runs", id],
    logs: (id: string) => ["runs", id, "logs"],
    files: (id: string) => ["runs", id, "files"],
    lint: (id: string) => ["runs", id, "lint"],
  },
  versions: (projectId: string, sourceId?: string) => forSource(["projects", projectId, "versions"], sourceId),
  analytics: {
    /** One day-by-day report. projectId is "all" when the report covers every project. */
    report: (orgId: string, projectId: string, from: string, to: string) => ["orgs", orgId, "analytics", projectId, from, to],
  },
  /** The operator health page: queues, workers, sandbox slots and GitHub quota. */
  admin: {
    health: ["admin", "health"],
    /** One dead-letter queue's messages. The queue is the key, so each queue caches on its own. */
    dlq: (queue: string) => ["admin", "dlq", queue],
  },
  /** Lint issues for one text. The text is the key, so an unchanged text is linted once. */
  lint: (content: string) => ["lint", content],
  /** Browser-side validation findings for one text. */
  validation: (content: string) => ["validation", content],
};
