import { type QueryClient, queryOptions, useMutation, useQueryClient } from "@tanstack/react-query";
import { AppError, failureFeedback, toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import { toast } from "@/ui";

export type HealthResponse = components["schemas"]["HealthResponse"];
type DlqListResponse = components["schemas"]["DlqListResponse"];
export type DlqMessageView = components["schemas"]["DlqMessageView"];

/** The queue whose messages have failed for good. The health page lists it last and flags it when it is not empty. */
export const DLQ_QUEUE = "generation.dlq";

/**
 * Both operator queries refresh every 10 s while the tab is visible, and stop in the background so an idle operator
 * tab does not poll.
 */
// Sent even while the browser is offline. A paused poll reports no error, so an offline page would keep old numbers
// on screen without the refresh line.
const POLLING = { refetchInterval: 10_000, refetchIntervalInBackground: false, networkMode: "always" } as const;

/** The platform health snapshot that feeds every panel. */
export const healthQuery = queryOptions({
  queryKey: qk.admin.health,
  queryFn: async (): Promise<HealthResponse> => {
    const { data, error, response } = await api.GET("/admin/health");
    if (!response.ok || data === undefined) throw toAppError(response, error);
    return data;
  },
  ...POLLING,
});

/** One dead-letter queue's messages. */
export function dlqQuery(queue: string) {
  return queryOptions({
    queryKey: qk.admin.dlq(queue),
    queryFn: async (): Promise<DlqListResponse> => {
      const { data, error, response } = await api.GET("/admin/dlq", { params: { query: { queue } } });
      if (!response.ok || data === undefined) throw toAppError(response, error);
      return data;
    },
    ...POLLING,
  });
}

interface DlqActionInput {
  messageId: string;
}

/**
 * The toasts and the refresh for a DLQ action. They sit in the mutation options, not in mutate(), so they still show
 * when the panel has gone. Both keys are read again on every outcome: the server may have acted before a response was
 * lost, and a 404 means the message has already left the queue.
 */
function dlqOutcome(queryClient: QueryClient, success: string) {
  return {
    // Sent even while offline. A paused mutation would leave the dialog pending, then send the action on reconnect
    // after the operator had moved on.
    networkMode: "always" as const,
    onSuccess: () => {
      toast.success(success);
    },
    onError: (error: unknown) => {
      if (error instanceof AppError && error.status === 404) toast.info("That message is no longer in the queue.");
      else toast.error(failureFeedback(error));
    },
    onSettled: () => {
      void queryClient.invalidateQueries({ queryKey: qk.admin.dlq(DLQ_QUEUE) });
      void queryClient.invalidateQueries({ queryKey: qk.admin.health });
    },
  };
}

export function useRequeueDlq() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async ({ messageId }: DlqActionInput): Promise<void> => {
      const { error, response } = await api.POST("/admin/dlq/{queue}/requeue", {
        params: { path: { queue: DLQ_QUEUE } },
        body: { messageId },
      });
      if (!response.ok) throw toAppError(response, error);
    },
    ...dlqOutcome(queryClient, "Message requeued."),
  });
}

export function useDiscardDlq() {
  const queryClient = useQueryClient();
  return useMutation({
    mutationFn: async ({ messageId }: DlqActionInput): Promise<void> => {
      const { error, response } = await api.POST("/admin/dlq/{queue}/discard", {
        params: { path: { queue: DLQ_QUEUE } },
        body: { messageId },
      });
      if (!response.ok) throw toAppError(response, error);
    },
    ...dlqOutcome(queryClient, "Message discarded."),
  });
}
