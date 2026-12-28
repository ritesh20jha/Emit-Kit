import { screen } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { beforeEach, expect, it } from "vitest";
import type { components } from "@/lib/api/generated/schema";
import { adminDlqHandler, adminHealthHandler } from "@/test/msw/handlers/admin";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";

/** Signs the user in with the given platform-admin status and global flags. */
function signedIn(isPlatformAdmin: boolean, features: components["schemas"]["FeatureFlag"][]) {
  server.use(http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, isPlatformAdmin, features })));
}

beforeEach(() => {
  stubViewport();
});

it.each([
  ["a signed-in user who is not a platform admin", false, ["OPS_HEALTH"]],
  ["an admin while OPS_HEALTH is off", true, []],
  ["a user who is neither an admin nor has the flag", false, []],
] as const)("renders the 404 page for %s", async (_, isPlatformAdmin, features) => {
  signedIn(isPlatformAdmin, [...features]);
  renderRoute("/admin/health");

  expect(await screen.findByRole("heading", { name: /not found/i })).toBeInTheDocument();
  expect(screen.queryByRole("heading", { name: "Health" })).not.toBeInTheDocument();
});

it("renders the page for a platform admin with OPS_HEALTH on", async () => {
  signedIn(true, ["OPS_HEALTH"]);
  server.use(adminHealthHandler, adminDlqHandler);
  renderRoute("/admin/health");

  expect(await screen.findByRole("heading", { name: "Health" })).toBeInTheDocument();
  expect(screen.getByText("Refreshes every 10 seconds.")).toBeInTheDocument();
});
