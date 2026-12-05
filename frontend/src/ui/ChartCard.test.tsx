import { render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { ChartCard } from "./ChartCard";

const table = {
  caption: "Runs per day",
  columns: [
    { key: "day", label: "Day" },
    { key: "success", label: "Succeeded" },
  ],
  rows: [
    { day: "2026-11-27", success: 4 },
    { day: "2026-11-28", success: null },
  ],
};

describe("ChartCard", () => {
  it("names the section region by its title", () => {
    render(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    expect(screen.getByRole("region", { name: "Runs per day" })).toBeInTheDocument();
  });
  it("shows a skeleton while loading and no chart or toggle", () => {
    render(<ChartCard title="Runs per day" state="loading" chart={<div>CHART</div>} table={table} />);
    expect(screen.queryByText("CHART")).not.toBeInTheDocument();
    expect(screen.queryByRole("button", { name: "Show as table" })).not.toBeInTheDocument();
    expect(screen.getByTestId("chart-skeleton")).toBeInTheDocument();
  });
  it("shows the empty message when state is empty", () => {
    render(<ChartCard title="Runs per day" state="empty" chart={<div>CHART</div>} table={table} />);
    expect(screen.getByText("No data for this range.")).toBeInTheDocument();
  });
  it("uses the custom empty message", () => {
    render(<ChartCard title="Runs per day" state="empty" emptyMessage="No runs yet." chart={null} table={table} />);
    expect(screen.getByText("No runs yet.")).toBeInTheDocument();
  });
  it("shows the error and calls onRetry", async () => {
    const onRetry = vi.fn();
    render(
      <ChartCard title="Runs per day" state="error" error={{ message: "Analytics failed", code: "INTERNAL" }}
        onRetry={onRetry} chart={null} table={table} />,
    );
    expect(screen.getByRole("alert")).toHaveTextContent("Analytics failed");
    await userEvent.click(screen.getByRole("button", { name: "Retry" }));
    expect(onRetry).toHaveBeenCalledOnce();
  });
  it("renders the chart when ready", () => {
    render(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    expect(screen.getByText("CHART")).toBeInTheDocument();
  });
  it("Show as table swaps the chart for an accessible table and back", async () => {
    render(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    await userEvent.click(screen.getByRole("button", { name: "Show as table" }));
    expect(screen.queryByText("CHART")).not.toBeInTheDocument();
    expect(screen.getByRole("table", { name: "Runs per day" })).toBeInTheDocument();
    expect(screen.getByRole("columnheader", { name: "Succeeded" })).toBeInTheDocument();
    expect(screen.getByRole("rowheader", { name: "2026-11-27" })).toBeInTheDocument();
    expect(screen.getByRole("cell", { name: "–" })).toBeInTheDocument(); // null shows an en dash
    expect(screen.getByRole("button", { name: "Show as chart" })).toHaveAttribute("aria-pressed", "true");
    await userEvent.click(screen.getByRole("button", { name: "Show as chart" }));
    expect(screen.getByText("CHART")).toBeInTheDocument();
  });
  it("exports ChartCard from the ui barrel", async () => {
    const barrel = await import("./index");
    expect(barrel.ChartCard).toBe(ChartCard);
    expect(barrel.runStatusColor("SUCCESS")).toBe("var(--color-status-success)");
  });
});
