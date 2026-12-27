import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { expect, it } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";

type Member = components["schemas"]["MemberResponse"];
type Org = components["schemas"]["OrgMembership"];

const org1Admin: Org = { orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role: "ADMIN" };
const MEMBERS: Member[] = [
  { userId: "u1", login: "octocat", name: "Octo Cat", avatarUrl: "https://example.test/o.png", role: "ADMIN", roleSource: "SYNC" },
  { userId: "u2", login: "hubot", name: null, avatarUrl: "https://example.test/h.png", role: "VIEWER", roleSource: "MANUAL" },
];

it("removing yourself leaves the members page, with no error and no second read of the list", async () => {
  stubViewport();
  const user = userEvent.setup();
  let removed = false;
  let listReads = 0;
  server.use(
    http.get("/api/v1/me", ({ request }) => {
      const scoped = new URL(request.url).searchParams.has("orgId");
      // Once the signed-in user has left org1, the session no longer lists it.
      const orgs = removed && !scoped ? [] : [org1Admin];
      return HttpResponse.json({ ...defaultMe, orgs, features: ["INVITES"] });
    }),
    http.post("/api/v1/me/sync-orgs", () => new HttpResponse(null, { status: 204 })),
    http.get("/api/v1/orgs/:orgId/members", () => {
      listReads += 1;
      // The org is no longer readable for this user, so a second read of the list would show an error.
      if (removed) {
        return HttpResponse.json(
          { type: "about:blank", title: "Not Found", status: 404, code: "NOT_FOUND", detail: "org not found" },
          { status: 404 },
        );
      }
      return HttpResponse.json(MEMBERS);
    }),
    http.delete("/api/v1/orgs/:orgId/members/:userId", () => {
      removed = true;
      return HttpResponse.json({ willReturnOnSync: false });
    }),
  );
  const router = renderRoute("/orgs/org1/members");

  await user.click(await screen.findByRole("button", { name: "Remove octocat" }));
  await user.click(await screen.findByRole("button", { name: "Remove member" }));

  // "/" picks the org from the cached session, so it only lands off the page if /me was refreshed first.
  await waitFor(() => expect(router.state.location.pathname).toBe("/"));
  expect(listReads).toBe(1);
  expect(screen.queryByRole("heading", { name: "Members" })).not.toBeInTheDocument();
  expect(screen.queryByRole("alert")).not.toBeInTheDocument();
});
