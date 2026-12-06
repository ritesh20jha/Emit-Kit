import { screen, waitFor, within } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { qk } from "@/lib/api/queryKeys";
import { defaultMe } from "@/test/msw/handlers/me";
import { orgHandlers } from "@/test/msw/handlers/org";
import { server } from "@/test/msw/server";
import { renderWithProviders } from "@/test/render";
import { OrgSettings } from "./OrgSettings";
import { SettingsLayout } from "./SettingsLayout";

const ROUTE = "/orgs/org1/settings";

/** Resolves once the org's flag list has loaded, so an absence assertion cannot pass while the tabs are still pending. */
function waitForFeatures(queryClient: ReturnType<typeof renderWithProviders>["queryClient"], orgId: string) {
  return waitFor(() => expect(queryClient.getQueryState(qk.features(orgId))?.status).toBe("success"));
}

describe("SettingsLayout", () => {
  it("renders the Settings header and no tab strip when every flag is off", async () => {
    const { queryClient } = renderWithProviders(
      <SettingsLayout orgId="org1">
        <p>body</p>
      </SettingsLayout>,
      { route: ROUTE, me: { ...defaultMe, features: [] } },
    );

    await waitForFeatures(queryClient, "org1");
    expect(screen.getByRole("heading", { level: 1, name: "Settings" })).toBeInTheDocument();
    expect(screen.queryByRole("navigation", { name: "Organization settings" })).not.toBeInTheDocument();
    expect(screen.getByText("body")).toBeInTheDocument();
  });

  it("shows Tokens when API_TOKENS is on for the org", async () => {
    server.use(
      http.get("/api/v1/me", ({ request }) =>
        HttpResponse.json({
          ...defaultMe,
          features: new URL(request.url).searchParams.get("orgId") === "org1" ? ["API_TOKENS"] : [],
        }),
      ),
    );
    renderWithProviders(
      <SettingsLayout orgId="org1">
        <p>body</p>
      </SettingsLayout>,
      { route: ROUTE, me: { ...defaultMe, features: [] } },
    );

    const nav = await screen.findByRole("navigation", { name: "Organization settings" });
    const links = within(nav).getAllByRole("link");
    expect(links.map((link) => link.textContent)).toEqual(["General", "Tokens"]);
    expect(links[0]).toHaveAttribute("href", "/orgs/org1/settings");
  });

  it("lists every settings tab, in order, with its path when all flags are on", async () => {
    server.use(
      http.get("/api/v1/me", ({ request }) =>
        HttpResponse.json({
          ...defaultMe,
          features:
            new URL(request.url).searchParams.get("orgId") === "org1"
              ? ["API_TOKENS", "INVITES", "NOTIFICATIONS", "DIRECT_PUBLISH"]
              : [],
        }),
      ),
    );
    renderWithProviders(
      <SettingsLayout orgId="org1">
        <p>body</p>
      </SettingsLayout>,
      { route: ROUTE, me: { ...defaultMe, features: [] } },
    );

    const nav = await screen.findByRole("navigation", { name: "Organization settings" });
    const links = within(nav).getAllByRole("link");
    expect(links.map((link) => link.textContent)).toEqual(["General", "Tokens", "Invites", "Notifications", "Credentials"]);
    expect(links.map((link) => link.getAttribute("href"))).toEqual([
      "/orgs/org1/settings",
      "/orgs/org1/settings/tokens",
      "/orgs/org1/settings/invites",
      "/orgs/org1/settings/notifications",
      "/orgs/org1/settings/credentials",
    ]);
    expect(links[0]).toHaveAttribute("aria-current", "page");
  });

  it("hides Invites for an org not on the allowlist", async () => {
    server.use(
      http.get("/api/v1/me", ({ request }) =>
        HttpResponse.json({
          ...defaultMe,
          features: new URL(request.url).searchParams.get("orgId") === "org2" ? ["INVITES"] : [],
        }),
      ),
    );
    const { queryClient } = renderWithProviders(
      <SettingsLayout orgId="org1">
        <p>body</p>
      </SettingsLayout>,
      { route: ROUTE, me: { ...defaultMe, features: [] } },
    );

    await waitForFeatures(queryClient, "org1");
    expect(screen.queryByRole("navigation", { name: "Organization settings" })).not.toBeInTheDocument();
    expect(screen.queryByRole("link", { name: "Invites" })).not.toBeInTheDocument();
  });
});

describe("OrgSettings", () => {
  it("renders no PageHeader of its own", async () => {
    server.use(...orgHandlers);
    renderWithProviders(<OrgSettings orgId="org1" />, { route: ROUTE });

    await screen.findByText("Slug");
    expect(screen.queryByRole("heading", { level: 1, name: "Settings" })).not.toBeInTheDocument();
  });
});
