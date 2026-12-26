import { act, render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { describe, expect, it, vi } from "vitest";
import { FilterBar, type FilterBarProps, type FilterField } from "./FilterBar";

// Radix Select measures itself with ResizeObserver, which jsdom does not implement.
globalThis.ResizeObserver ??= class {
  observe() {}
  unobserve() {}
  disconnect() {}
} as unknown as typeof ResizeObserver;

// jsdom lacks the pointer-capture and scroll APIs that Radix Select calls when it opens.
Element.prototype.hasPointerCapture = () => false;
Element.prototype.releasePointerCapture = () => {};
Element.prototype.scrollIntoView = () => {};

const FIELDS: FilterField[] = [
  { key: "actor", label: "Actor", kind: "text" },
  {
    key: "action",
    label: "Action",
    kind: "select",
    options: [
      { value: "all", label: "All actions" },
      { value: "run.trigger", label: "run.trigger" },
    ],
  },
  { key: "targetType", label: "Target type", kind: "text" },
  { key: "from", label: "From", kind: "date" },
];

const PAUSE_MS = 300;

/** Real time, so the pause runs as it does in the browser. Fake timers stall user-event and RTL's waits. */
function sleep(ms: number) {
  return act(() => new Promise<void>((resolve) => setTimeout(resolve, ms)));
}

/** The bar with a parent that does not write back, so each test sees exactly what the bar emitted. */
function renderBar(values: Record<string, string> = {}, extra: Partial<FilterBarProps> = {}) {
  const onChange = vi.fn();
  const onClear = extra.onClear;
  const user = userEvent.setup();
  const utils = render(<FilterBar fields={FIELDS} values={values} onChange={onChange} {...extra} />);
  const rerenderWith = (next: Record<string, string>) =>
    utils.rerender(<FilterBar fields={FIELDS} values={next} onChange={onChange} onClear={onClear} />);
  return { user, onChange, rerenderWith };
}

describe("FilterBar", () => {
  it("labels every control with its visible label", () => {
    renderBar();

    expect(screen.getByLabelText("Actor")).toBeInTheDocument();
    expect(screen.getByRole("combobox", { name: "Action" })).toBeInTheDocument();
    expect(screen.getByLabelText("Target type")).toBeInTheDocument();
    expect(screen.getByLabelText("From")).toBeInTheDocument();
  });

  it("emits typed text only after the pause", async () => {
    const { user, onChange } = renderBar();

    await user.type(screen.getByLabelText("Actor"), "u1");
    await sleep(PAUSE_MS / 2);
    expect(onChange).not.toHaveBeenCalled();

    await waitFor(() => expect(onChange).toHaveBeenCalledWith({ actor: "u1" }));
    await sleep(PAUSE_MS);
    expect(onChange).toHaveBeenCalledTimes(1);
  });

  it("two text fields edited within the pause are sent in one change", async () => {
    const { user, onChange } = renderBar();

    await user.type(screen.getByLabelText("Actor"), "u1");
    await user.type(screen.getByLabelText("Target type"), "run");

    await waitFor(() => expect(onChange).toHaveBeenCalledTimes(1));
    expect(onChange).toHaveBeenCalledWith({ actor: "u1", targetType: "run" });
  });

  it("a select changed during the pause sends the pending text with it and cancels the pause", async () => {
    const { user, onChange } = renderBar();

    await user.type(screen.getByLabelText("Actor"), "u1");
    await user.click(screen.getByRole("combobox", { name: "Action" }));
    await user.click(await screen.findByRole("option", { name: "run.trigger" }));

    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenLastCalledWith({ actor: "u1", action: "run.trigger" });
    await sleep(PAUSE_MS + 50);
    expect(onChange).toHaveBeenCalledTimes(1);
  });

  it("Clear all during the pause cancels the draft and sends an empty map", async () => {
    const { user, onChange } = renderBar();

    await user.type(screen.getByLabelText("Actor"), "u1");
    await user.click(screen.getByRole("button", { name: "Clear all" }));
    await sleep(PAUSE_MS + 50);

    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith({});
    expect(screen.getByLabelText("Actor")).toHaveValue("");
  });

  it("Clear all is shown only when a filter is set or a draft is pending", async () => {
    const { user, rerenderWith } = renderBar();
    expect(screen.queryByRole("button", { name: "Clear all" })).not.toBeInTheDocument();

    await user.type(screen.getByLabelText("Actor"), "u");
    expect(screen.getByRole("button", { name: "Clear all" })).toBeInTheDocument();

    await sleep(PAUSE_MS + 50);
    rerenderWith({});
    expect(screen.queryByRole("button", { name: "Clear all" })).not.toBeInTheDocument();

    rerenderWith({ actor: "u" });
    expect(screen.getByRole("button", { name: "Clear all" })).toBeInTheDocument();
  });

  it("a value changed from outside replaces the draft and is not sent", async () => {
    const { user, onChange, rerenderWith } = renderBar();

    await user.type(screen.getByLabelText("Actor"), "abc");
    rerenderWith({ actor: "zzz" });

    expect(screen.getByLabelText("Actor")).toHaveValue("zzz");
    await sleep(PAUSE_MS + 50);
    expect(onChange).not.toHaveBeenCalled();
  });

  it("the bar's own commit does not overwrite a trailing space being typed", async () => {
    const { user, onChange, rerenderWith } = renderBar();

    await user.type(screen.getByLabelText("Actor"), "foo ");
    await waitFor(() => expect(onChange).toHaveBeenCalledWith({ actor: "foo " }));

    // The URL parser trims the value before it comes back.
    rerenderWith({ actor: "foo" });
    expect(screen.getByLabelText("Actor")).toHaveValue("foo ");
  });

  it("a cleared text field is absent from the emitted map, not an empty string", async () => {
    const { user, onChange } = renderBar();

    await user.type(screen.getByLabelText("Actor"), "u1");
    await user.clear(screen.getByLabelText("Actor"));

    await waitFor(() => expect(onChange).toHaveBeenCalledWith({}));
  });

  it("a date typed in the pause is sent with the day as it was typed", async () => {
    const { user, onChange } = renderBar();

    await user.type(screen.getByLabelText("From"), "2026-11-01");

    await waitFor(() => expect(onChange).toHaveBeenCalledWith({ from: "2026-11-01" }));
  });

  it("Clear all calls onClear instead of onChange when the bar has one", async () => {
    const onClear = vi.fn();
    const { user, onChange } = renderBar({ actor: "u1" }, { onClear });

    await user.click(screen.getByRole("button", { name: "Clear all" }));

    expect(onClear).toHaveBeenCalledTimes(1);
    expect(onChange).not.toHaveBeenCalled();
  });

  it("Clear all moves focus to the first control, since the button unmounts", async () => {
    const { user } = renderBar({ actor: "u1" });

    await user.click(screen.getByRole("button", { name: "Clear all" }));

    expect(screen.getByLabelText("Actor")).toHaveFocus();
  });

  it("text typed straight after Clear all, before the URL catches up, is kept", async () => {
    const { user, onChange, rerenderWith } = renderBar({ actor: "old" });

    await user.click(screen.getByRole("button", { name: "Clear all" }));
    expect(screen.getByLabelText("Actor")).toHaveValue("");
    await user.type(screen.getByLabelText("Actor"), "x");
    rerenderWith({});

    expect(screen.getByLabelText("Actor")).toHaveValue("x");
    await waitFor(() => expect(onChange).toHaveBeenLastCalledWith({ actor: "x" }));
  });

  it("an outside removal of a value that came back from outside is not mistaken for the bar's echo", async () => {
    const { user, onChange, rerenderWith } = renderBar({ actor: "u1" });

    await user.click(screen.getByRole("button", { name: "Clear all" }));
    rerenderWith({});
    rerenderWith({ actor: "u1" });
    await user.type(screen.getByLabelText("Actor"), "x");
    rerenderWith({});

    expect(screen.getByLabelText("Actor")).toHaveValue("");
    await sleep(PAUSE_MS + 50);
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith({});
  });

  it("a value changed from outside replaces the draft even when the bar never sent that key", async () => {
    const { user, onChange, rerenderWith } = renderBar({ actor: "old" });

    await user.type(screen.getByLabelText("Actor"), "x");
    rerenderWith({});

    expect(screen.getByLabelText("Actor")).toHaveValue("");
    await sleep(PAUSE_MS + 50);
    expect(onChange).not.toHaveBeenCalled();
  });
});
