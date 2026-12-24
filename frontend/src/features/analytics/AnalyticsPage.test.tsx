import { screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { http, HttpResponse } from "msw";
import { beforeEach, expect, it } from "vitest";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";

beforeEach(() => {
  stubViewport();
  server.use(http.get("/api/v1/me", () => HttpResponse.json({ ...defaultMe, features: ["ANALYTICS"] })));
});

it("choosing 90 days writes range=90 to the URL", async () => {
  const user = userEvent.setup();
  const router = renderRoute("/orgs/org1/analytics");

  await user.click(await screen.findByRole("radio", { name: "90 days" }));

  expect(screen.getByRole("radio", { name: "90 days" })).toBeChecked();
  await waitFor(() => expect(router.state.location.search).toMatchObject({ range: 90 }));
});

it("a range change keeps the project in the URL", async () => {
  const user = userEvent.setup();
  const router = renderRoute("/orgs/org1/analytics?projectId=p1");

  await user.click(await screen.findByRole("radio", { name: "7 days" }));

  await waitFor(() => expect(router.state.location.search).toMatchObject({ range: 7, projectId: "p1" }));
});
