import { queryOptions, useMutation, useQueryClient } from "@tanstack/react-query";
import { AppError, failureFeedback, toAppError } from "@/lib/api/appError";
import { api } from "@/lib/api/client";
import type { components } from "@/lib/api/generated/schema";
import { qk } from "@/lib/api/queryKeys";
import type { Me } from "@/lib/auth/session";
import { toast } from "@/ui";

export type Member = components["schemas"]["MemberResponse"];
export type Role = components["schemas"]["Role"];
export type RemoveResult = components["schemas"]["RemoveMemberResponse"];

export function membersQuery(orgId: string) {
  return queryOptions({
    queryKey: qk.orgs.members(orgId),
    queryFn: async (): Promise<Member[]> => {
      const { data, error, response } = await api.GET("/orgs/{orgId}/members", { params: { path: { orgId } } });
      if (!response.ok) throw toAppError(response, error);
      return data as Member[];
    },
  });
}

/**
 * Changes one member's role. The row changes at once; a failure puts the previous list back and toasts why.
 * The list is refetched afterwards, so the source column shows the server's value (Set manually).
 */
export function useChangeRole(orgId: string) {
  const queryClient = useQueryClient();
  const key = qk.orgs.members(orgId);
  return useMutation({
    mutationFn: async ({ userId, role }: { userId: string; role: Role }): Promise<Member> => {
      const { data, error, response } = await api.PATCH("/orgs/{orgId}/members/{userId}", {
        params: { path: { orgId, userId } },
        body: { role },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as Member;
    },
    onMutate: async ({ userId, role }) => {
      await queryClient.cancelQueries({ queryKey: key });
      const previous = queryClient.getQueryData<Member[]>(key);
      queryClient.setQueryData<Member[]>(key, (rows) =>
        rows?.map((row) => (row.userId === userId ? { ...row, role } : row)),
      );
      return { previous };
    },
    onError: (error, _variables, context) => {
      queryClient.setQueryData(key, context?.previous);
      toast.error(failureFeedback(error));
    },
    // A self-demotion changes what /me says about the signed-in user, so the session is refetched too. Exact, so the
    // quota query under ["me"] is left alone.
    onSettled: () =>
      Promise.all([
        queryClient.invalidateQueries({ queryKey: key }),
        queryClient.invalidateQueries({ queryKey: qk.me, exact: true }),
      ]),
  });
}

/** Puts one row back at its old place, unless a refetch has already brought it back. */
function restoreRow(rows: Member[] | undefined, row: Member, index: number): Member[] | undefined {
  if (!rows || rows.some((member) => member.userId === row.userId)) return rows;
  const next = [...rows];
  next.splice(Math.min(index, next.length), 0, row);
  return next;
}

/**
 * Removes one member. The row leaves the list at once. A failure puts back only that member's row, so a removal still
 * in flight is not undone. The toasts live in the options, not the call, so each removal reports its own outcome even
 * when another starts before it settles.
 *
 * When the signed-in user removes themselves, /me is refreshed first (awaited), then `onSelfRemoved` runs, and the
 * member list is not read again: the caller is expected to leave the page.
 */
export function useRemoveMember(orgId: string, onSelfRemoved?: () => void) {
  const queryClient = useQueryClient();
  const key = qk.orgs.members(orgId);
  const mutationKey = [...key, "remove"];
  const isSelf = (userId: string) => userId === queryClient.getQueryData<Me>(qk.me)?.id;
  return useMutation({
    mutationKey,
    mutationFn: async ({ userId }: { userId: string; login: string }): Promise<RemoveResult> => {
      const { data, error, response } = await api.DELETE("/orgs/{orgId}/members/{userId}", {
        params: { path: { orgId, userId } },
      });
      if (!response.ok) throw toAppError(response, error);
      return data as RemoveResult;
    },
    onMutate: async ({ userId }) => {
      await queryClient.cancelQueries({ queryKey: key });
      const rows = queryClient.getQueryData<Member[]>(key);
      const index = rows?.findIndex((row) => row.userId === userId) ?? -1;
      queryClient.setQueryData<Member[]>(key, (current) => current?.filter((row) => row.userId !== userId));
      return { removed: index >= 0 ? rows?.[index] : undefined, index };
    },
    onSuccess: async ({ willReturnOnSync }, { userId, login }) => {
      toast.success(
        willReturnOnSync
          ? `Removed ${login}. They come back on the next GitHub sync.`
          : `Removed ${login} from the organization.`,
      );
      if (isSelf(userId)) {
        // Exact, so the quota query under ["me"] is left alone. Awaited: "/" picks an org from the cached session.
        await queryClient.invalidateQueries({ queryKey: qk.me, exact: true });
        onSelfRemoved?.();
      }
    },
    onError: (error, _variables, context) => {
      if (context?.removed) {
        const { removed, index } = context;
        queryClient.setQueryData<Member[]>(key, (current) => restoreRow(current, removed, index));
      }
      toast.error(failureFeedback(error));
    },
    onSettled: (data, error, { userId }) => {
      const refetches: Promise<unknown>[] = [];
      // A refused removal means the role this session was built on is out of date, so /me is read again.
      if (error instanceof AppError && error.status === 403) {
        refetches.push(queryClient.invalidateQueries({ queryKey: qk.me, exact: true }));
      }
      // The signed-in user's own removal left this page, and the list now answers 404 for it: it is not read again.
      const leftPage = data !== undefined && isSelf(userId);
      // Only the last removal to settle refetches. An earlier refetch would bring back a member whose removal is
      // still in flight. This mutation still counts as pending here, so a count of one means it is the last.
      if (!leftPage && queryClient.isMutating({ mutationKey, exact: true }) === 1) {
        refetches.push(queryClient.invalidateQueries({ queryKey: key }));
      }
      return Promise.all(refetches);
    },
  });
}
