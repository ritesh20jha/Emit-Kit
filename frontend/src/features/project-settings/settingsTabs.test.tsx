import { screen } from "@testing-library/react";
import { expect, test } from "vitest";
import { projectHandlers } from "@/test/msw/handlers/projects";
import { server } from "@/test/msw/server";
import { renderRoute, stubViewport } from "@/test/renderRoute";
import { SETTINGS_TABS, settingsTabs } from "./settingsTabs";

test("settingsTabs hides a row whose flag is off and shows a flag-less row always", () => {
  expect(settingsTabs("p1", new Set()).map((tab) => tab.label)).toEqual(["General"]);
  expect(settingsTabs("p1", new Set(["MULTI_SPEC"]))).toEqual([
    { to: "/projects/p1/settings", label: "General" },
    { to: "/projects/p1/settings/sources", label: "Spec sources" },
  ]);
});

test("a row added by PUB-08 ({ path: '/publishing', flag: 'DIRECT_PUBLISH' }) appears only with DIRECT_PUBLISH on", () => {
  const rows = [...SETTINGS_TABS, { path: "/publishing" as const, label: "Publishing", flag: "DIRECT_PUBLISH" as const }];
  expect(settingsTabs("p1", new Set(["MULTI_SPEC"]), rows).map((tab) => tab.label)).toEqual(["General", "Spec sources"]);
  expect(settingsTabs("p1", new Set(["DIRECT_PUBLISH"]), rows).map((tab) => tab.label)).toEqual(["General", "Publishing"]);
  expect(settingsTabs("p1", new Set(["DIRECT_PUBLISH"]), rows)[1]).toEqual({
    to: "/projects/p1/settings/publishing",
    label: "Publishing",
  });
});

test("General settings still render at /settings", async () => {
  stubViewport();
  server.use(...projectHandlers);
  renderRoute("/projects/p1/settings");

  expect(await screen.findByRole("heading", { name: "Webhook" })).toBeInTheDocument();
  expect(screen.queryByRole("navigation", { name: "Project settings" })).not.toBeInTheDocument();
});
