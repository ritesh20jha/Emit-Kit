import { http, HttpResponse } from "msw";
import type { components } from "@/lib/api/generated/schema";

export type HealthResponse = components["schemas"]["HealthResponse"];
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
export const deadLetterQueue = { name: "generation.dlq", messages: 3, consumers: 0 };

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
