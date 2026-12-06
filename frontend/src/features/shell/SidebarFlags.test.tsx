import { screen, waitFor, within } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { qk } from "@/lib/api/queryKeys";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderWithProviders } from "@/test/render";
import { Sidebar } from "./Sidebar";

const orgs = [{ orgId: "org1", name: "Acme", slug: "acme", isPersonal: false, role: "ADMIN" as const }];

/** Serves `flags` for org1's features query and an empty list for every other org. */
function featuresForOrg1(flags: string[]) {
  server.use(
    http.get("/api/v1/me", ({ request }) =>
      HttpResponse.json({
        ...defaultMe,
        features: new URL(request.url).searchParams.get("orgId") === "org1" ? flags : [],
      }),
    ),
  );
}

/** Resolves once org1's flag list has loaded, so an absence assertion cannot pass while the entries are still pending. */
function renderSidebar(route: string) {
  const rendered = renderWithProviders(<Sidebar orgs={orgs} currentOrgId="org1" />, { route, me: { ...defaultMe, features: [] } });
  return {
    ...rendered,
    settled: () => waitFor(() => expect(rendered.queryClient.getQueryState(qk.features("org1"))?.status).toBe("success")),
  };
}

function orgLinks() {
  return within(screen.getByRole("navigation", { name: "Organization" })).getAllByRole("link");
}

describe("Sidebar flag-gated entries", () => {
  it("hides Analytics and Audit when their flags are off", async () => {
    const { settled } = renderSidebar("/orgs/org1");

    await settled();
    expect(screen.queryByRole("link", { name: "Analytics" })).not.toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "Audit" })).not.toBeInTheDocument();
    expect(screen.getByRole("link", { name: "Settings" })).toBeInTheDocument();
  });

  it("keeps the v1 entries and their order", async () => {
    const { settled } = renderSidebar("/orgs/org1");

    await settled();
    expect(orgLinks().map((link) => link.textContent)).toEqual(["Projects", "Members", "Settings"]);
  });

  it("shows Analytics only when ANALYTICS is on for the org", async () => {
    featuresForOrg1(["ANALYTICS"]);
    const { settled } = renderSidebar("/orgs/org1");

    expect(await screen.findByRole("link", { name: "Analytics" })).toHaveAttribute("href", "/orgs/org1/analytics");
    await settled();
    expect(screen.queryByRole("link", { name: "Audit" })).not.toBeInTheDocument();
  });

  it("shows Audit only when AUDIT_LOG is on", async () => {
    featuresForOrg1(["AUDIT_LOG"]);
    renderSidebar("/orgs/org1");

    expect(await screen.findByRole("link", { name: "Audit" })).toHaveAttribute("href", "/orgs/org1/audit");
    expect(screen.queryByRole("link", { name: "Analytics" })).not.toBeInTheDocument();
  });

  it("keeps Settings current on its sub-pages, but not Projects", async () => {
    const { settled } = renderSidebar("/orgs/org1/settings/tokens");

    await settled();
    expect(screen.getByRole("link", { name: "Settings" })).toHaveAttribute("aria-current", "page");
    expect(screen.getByRole("link", { name: "Projects" })).not.toHaveAttribute("aria-current");
  });
});
