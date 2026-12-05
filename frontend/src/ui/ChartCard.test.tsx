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
    expect(screen.getByRole("button", { name: "Show as chart" })).not.toHaveAttribute("aria-pressed");
    await userEvent.click(screen.getByRole("button", { name: "Show as chart" }));
    expect(screen.getByText("CHART")).toBeInTheDocument();
  });
  it("labels the chart wrapper as an image named by the title", () => {
    render(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    expect(screen.getByRole("img", { name: "Runs per day" })).toHaveTextContent("CHART");
  });
  it("marks the section aria-busy only while loading", () => {
    const { rerender } = render(<ChartCard title="Runs per day" state="loading" chart={null} table={table} />);
    expect(screen.getByRole("region", { name: "Runs per day" })).toHaveAttribute("aria-busy", "true");
    rerender(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    expect(screen.getByRole("region", { name: "Runs per day" })).not.toHaveAttribute("aria-busy");
  });
  it("applies a column format to each cell", async () => {
    const percent = {
      caption: "Success rate",
      columns: [
        { key: "day", label: "Day" },
        { key: "rate", label: "Rate", format: (value: number | string | null) => (value === null ? "n/a" : `${value}%`) },
      ],
      rows: [
        { day: "2026-11-27", rate: 4 },
        { day: "2026-11-28", rate: null },
      ],
    };
    render(<ChartCard title="Success rate" state="ready" chart={<div>CHART</div>} table={percent} />);
    await userEvent.click(screen.getByRole("button", { name: "Show as table" }));
    expect(screen.getByRole("cell", { name: "4%" })).toBeInTheDocument();
    expect(screen.getByRole("cell", { name: "n/a" })).toBeInTheDocument();
  });
  it("shows numbers with String(value) when a column has no format", async () => {
    render(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    await userEvent.click(screen.getByRole("button", { name: "Show as table" }));
    expect(screen.getByRole("cell", { name: "4" })).toBeInTheDocument();
  });
  it("keeps the table view across a refetch", async () => {
    const { rerender } = render(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    await userEvent.click(screen.getByRole("button", { name: "Show as table" }));
    rerender(<ChartCard title="Runs per day" state="loading" chart={<div>CHART</div>} table={table} />);
    rerender(<ChartCard title="Runs per day" state="ready" chart={<div>CHART</div>} table={table} />);
    expect(screen.getByRole("table", { name: "Runs per day" })).toBeInTheDocument();
    expect(screen.queryByText("CHART")).not.toBeInTheDocument();
  });
  it("exports ChartCard from the ui barrel", async () => {
    const barrel = await import("./index");
    expect(barrel.ChartCard).toBe(ChartCard);
    expect(barrel.runStatusColor("SUCCESS")).toBe("var(--color-status-success)");
  });
});
