import { QueryClient } from "@tanstack/react-query";
import { screen, waitFor } from "@testing-library/react";
import { http, HttpResponse } from "msw";
import { describe, expect, it } from "vitest";
import { qk } from "@/lib/api/queryKeys";
import { defaultMe } from "@/test/msw/handlers/me";
import { server } from "@/test/msw/server";
import { renderWithProviders } from "@/test/render";
import { Feature } from "./Feature";
import type { FeatureFlag } from "./flags";
import { featuresQueryOptions } from "./queries";
import { useFeatureStatus } from "./useFeature";

function Probe({ flag, orgId }: { flag: FeatureFlag; orgId?: string }) {
  return <output data-testid={orgId ?? "global"}>{useFeatureStatus(flag, orgId)}</output>;
}

const neverResolves = http.get("/api/v1/me", () => new Promise<never>(() => {}));

describe("useFeatureStatus", () => {
  it("global: on when the flag is in me.features", () => {
    renderWithProviders(<Probe flag="ANALYTICS" />, { me: { ...defaultMe, features: ["ANALYTICS"] } });

    expect(screen.getByTestId("global").textContent).toBe("on");
  });

  it("global: pending while /me is loading", () => {
    server.use(neverResolves);
    renderWithProviders(<Probe flag="ANALYTICS" />);

    expect(screen.getByTestId("global").textContent).toBe("pending");
  });

  it("global: off when the flag is absent", () => {
    renderWithProviders(<Probe flag="ANALYTICS" />, { me: { ...defaultMe, features: ["AUDIT_LOG"] } });

    expect(screen.getByTestId("global").textContent).toBe("off");
  });

  it("global: off when /me fails", async () => {
    server.use(
      http.get(
        "/api/v1/me",
        () =>
          HttpResponse.json(
            { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" },
            { status: 500 },
          ),
      ),
    );
    renderWithProviders(<Probe flag="ANALYTICS" />);

    await waitFor(() => expect(screen.getByTestId("global").textContent).toBe("off"));
  });

  it("orgScoped: reads GET /me?orgId= and ignores the global list", async () => {
    server.use(
      http.get("/api/v1/me", ({ request }) => {
        const orgId = new URL(request.url).searchParams.get("orgId");
        return HttpResponse.json({ ...defaultMe, features: orgId === "org1" ? ["ANALYTICS"] : [] });
      }),
    );
    renderWithProviders(
      <>
        <Probe flag="ANALYTICS" orgId="org1" />
        <Probe flag="ANALYTICS" orgId="org2" />
      </>,
      { me: defaultMe },
    );

    await waitFor(() => expect(screen.getByTestId("org1").textContent).toBe("on"));
    expect(screen.getByTestId("org2").textContent).toBe("off");
  });

  it("orgScoped: off when the request fails", async () => {
    server.use(
      http.get(
        "/api/v1/me",
        () =>
          HttpResponse.json(
            { type: "about:blank", title: "Server error", status: 500, code: "INTERNAL" },
            { status: 500 },
          ),
      ),
    );
    renderWithProviders(<Probe flag="ANALYTICS" orgId="org1" />);

    await waitFor(() => expect(screen.getByTestId("org1").textContent).toBe("off"));
  });

  it("featuresQueryOptions: ensureQueryData returns the org's flags and caches them under qk.features(orgId)", async () => {
    server.use(
      http.get("/api/v1/me", ({ request }) => {
        const orgId = new URL(request.url).searchParams.get("orgId");
        return HttpResponse.json({ ...defaultMe, features: orgId === "org1" ? ["AUDIT_LOG"] : [] });
      }),
    );
    const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });

    const features = await queryClient.ensureQueryData(featuresQueryOptions("org1"));

    expect(features).toEqual(["AUDIT_LOG"]);
    expect(queryClient.getQueryData(qk.features("org1"))).toEqual(["AUDIT_LOG"]);
  });
});

describe("Feature", () => {
  it("renders fallback when off and while pending", () => {
    const off = renderWithProviders(
      <Feature flag="AUDIT_LOG" fallback={<p>off</p>}>
        on
      </Feature>,
      { me: { ...defaultMe, features: [] } },
    );

    expect(screen.getByText("off")).toBeInTheDocument();
    expect(screen.queryByText("on")).not.toBeInTheDocument();
    off.unmount();

    server.use(neverResolves);
    renderWithProviders(
      <Feature flag="AUDIT_LOG" fallback={<p>off</p>}>
        on
      </Feature>,
    );

    expect(screen.getByText("off")).toBeInTheDocument();
    expect(screen.queryByText("on")).not.toBeInTheDocument();
  });

  it("renders children when on", () => {
    renderWithProviders(
      <Feature flag="AUDIT_LOG" fallback={<p>off</p>}>
        on
      </Feature>,
      { me: { ...defaultMe, features: ["AUDIT_LOG"] } },
    );

    expect(screen.getByText("on")).toBeInTheDocument();
    expect(screen.queryByText("off")).not.toBeInTheDocument();
  });
});
