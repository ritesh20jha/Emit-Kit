import { screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import type { ReactNode } from "react";
import { beforeEach, expect, it, vi } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { analyticsHandler } from "@/test/msw/handlers/analytics";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";

type Org = components["schemas"]["OrgMembership"];

// jsdom has no layout, so ResponsiveContainer would wait for a size it never gets. Every chart gets a fixed one.
vi.mock("recharts", async (importOriginal) => {
  const { cloneElement, createElement, isValidElement } = await import("react");
  const actual = await importOriginal<typeof import("recharts")>();
  return {
    ...actual,
    ResponsiveContainer: ({ children }: { children: ReactNode }) =>
      createElement(
        "div",
        { style: { width: 600, height: 256 } },
        isValidElement(children) ? cloneElement(children, { width: 600, height: 256 } as object) : children,
      ),
  };
});

const org1Admin: Org = { orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role: "ADMIN" };

/** Signs the user into `orgs` with `features` on, for every org. */
function signedIn(orgs: Org[], features: components["schemas"]["FeatureFlag"][]) {
  server.use(http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, orgs, features })));
}

beforeEach(() => {
  stubViewport();
  server.use(analyticsHandler, http.get("/api/v1/orgs/:orgId/projects", () => HttpResponse.json({ items: [], nextCursor: null })));
});

it("renders the 404 page when ANALYTICS is off for the org", async () => {
  signedIn([org1Admin], []);
  renderRoute("/orgs/org1/analytics");

  expect(await screen.findByRole("heading", { name: /not found/i })).toBeInTheDocument();
});

it("renders the page when ANALYTICS is on for the org", async () => {
  signedIn([org1Admin], ["ANALYTICS"]);
  renderRoute("/orgs/org1/analytics");

  expect(await screen.findByRole("heading", { name: "Analytics" })).toBeInTheDocument();
});

it("opening ?range=7 selects 7 days", async () => {
  signedIn([org1Admin], ["ANALYTICS"]);
  renderRoute("/orgs/org1/analytics?range=7");

  expect(await screen.findByRole("radio", { name: "7 days" })).toBeChecked();
  expect(screen.getByRole("radio", { name: "30 days" })).not.toBeChecked();
});

it("falls back to range 30 for an unknown range value", async () => {
  signedIn([org1Admin], ["ANALYTICS"]);
  renderRoute("/orgs/org1/analytics?range=14");

  expect(await screen.findByRole("radio", { name: "30 days" })).toBeChecked();
});

it("shows NoAccessState for a non-member", async () => {
  signedIn([org1Admin], ["ANALYTICS"]);
  renderRoute("/orgs/org2/analytics");

  expect(await screen.findByText("You need admin access to view analytics. Ask an org admin.")).toBeInTheDocument();
  expect(screen.getByRole("heading", { name: "Analytics" })).toBeInTheDocument();
});

it("a failed flag request shows ErrorState, and Retry then shows the page", async () => {
  const user = userEvent.setup();
  let orgScopedCalls = 0;
  server.use(
    http.get("/api/v1/me", ({ request }) => {
      // Only the first org-scoped call fails. The unscoped /me that the _app guard reads must keep working.
      if (new URL(request.url).searchParams.has("orgId") && orgScopedCalls++ === 0) {
        return HttpResponse.json({ type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" }, { status: 500 });
      }
      return HttpResponse.json({ ...defaultMe, orgs: [org1Admin], features: ["ANALYTICS"] });
    }),
  );
  renderRoute("/orgs/org1/analytics");

  await user.click(await screen.findByRole("button", { name: "Retry" }));

  expect(await screen.findByRole("heading", { name: "Analytics" })).toBeInTheDocument();
});
