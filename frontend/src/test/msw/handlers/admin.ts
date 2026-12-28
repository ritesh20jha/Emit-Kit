import { http, HttpResponse } from "msw";
import type { components } from "@/lib/api/generated/schema";

export type HealthResponse = components["schemas"]["HealthResponse"];
export type DlqListResponse = components["schemas"]["DlqListResponse"];
export type DlqMessageView = components["schemas"]["DlqMessageView"];
type WorkerView = HealthResponse["workers"][number];

/** The one worker in the fixture: busy with one run, three of four slots free. */
export const healthyWorker: WorkerView = {
  instanceId: "worker-7f3a-01JX",
  host: "worker-7f3a.internal",
  startedAt: "2026-12-28T08:00:00Z",
  heartbeatAt: "2026-12-28T09:59:50Z",
  inFlightRunIds: ["01JXRUN1"],
  sandboxSlotsUsed: 1,
  sandboxSlotsTotal: 4,
  checksWaitingForSlot: 0,
};

/** The dead-letter queue as the API lists it, with messages in it. */
export const deadLetterQueue = { name: "generation.dlq", messages: 2, consumers: 0 };

/** A message that was rejected three times and belongs to a run. */
export const rejectedDeadLetter: DlqMessageView = {
  messageId: "3f9c0a1b2d4e5f60718293a4b5c6d7e8",
  runId: "01JXRUN1",
  jobId: "job-01JXJOB1",
  deathReason: "rejected",
  deathCount: 3,
  exchange: "generation",
  routingKey: "generation.jobs",
  headers: {},
};

/** A message as the broker really leaves it: no death reason, no deaths yet, and no run. */
export const freshDeadLetter: DlqMessageView = {
  messageId: "b71d2e4f9a0c4d3e8f7a6b5c4d3e2f10",
  runId: null,
  jobId: null,
  deathReason: null,
  deathCount: 0,
  exchange: "generation",
  routingKey: "generation.jobs",
  headers: {},
};

export const dlqFixture: DlqListResponse = {
  queue: "generation.dlq",
  messages: [rejectedDeadLetter, freshDeadLetter],
  truncated: false,
};

/** A healthy platform: the five queues (one retry queue has messages), one busy worker and two quota readings. */
export const healthFixture: HealthResponse = {
  rabbitmq: {
    available: true,
    queues: [
      { name: "generation.jobs", messages: 14, consumers: 2 },
      { name: "generation.retry.10s", messages: 0, consumers: 0 },
      { name: "generation.retry.60s", messages: 3, consumers: 0 },
      { name: "generation.retry.300s", messages: 0, consumers: 0 },
      deadLetterQueue,
    ],
  },
  sandbox: { used: 1, total: 4, waiting: 0 },
  workers: [healthyWorker],
  github: [
    { userId: "u1", remaining: 412, resetAt: "2026-12-28T11:00:00Z" },
    { userId: "u2", remaining: 87, resetAt: "2026-12-28T11:30:00Z" },
  ],
};

export const adminHealthHandler = http.get("/api/v1/admin/health", () => HttpResponse.json(healthFixture));

export const adminDlqHandler = http.get("/api/v1/admin/dlq", () => HttpResponse.json(dlqFixture));
