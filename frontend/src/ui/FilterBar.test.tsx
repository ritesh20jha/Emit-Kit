import { act, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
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

// Every test runs on a fake clock. The pause is advanced by hand, so a slow or loaded machine cannot end it early.
beforeEach(() => {
  vi.useFakeTimers();
});

afterEach(() => {
  vi.useRealTimers();
});

/** Moves the fake clock on, and lets the effects that the pause starts or cancels run. */
function advance(ms: number) {
  act(() => {
    vi.advanceTimersByTime(ms);
  });
}

/**
 * Types into a box as one change. fireEvent is used, not user-event: user-event's own waits run on the clock the test
 * controls, so the pause could end inside a single keystroke.
 */
function setText(field: HTMLElement, value: string) {
  fireEvent.change(field, { target: { value } });
}

/** Picks an Action option by keyboard: Radix Select opens on Enter and selects on Enter. */
function chooseAction(name: string) {
  fireEvent.keyDown(screen.getByRole("combobox", { name: "Action" }), { key: "Enter" });
  fireEvent.keyDown(screen.getByRole("option", { name }), { key: "Enter" });
}

/** The bar with a parent that does not write back, so each test sees exactly what the bar emitted. */
function renderBar(values: Record<string, string> = {}, extra: Partial<FilterBarProps> = {}) {
  const onChange = vi.fn();
  const props = { fields: FIELDS, onChange, ...extra };
  const utils = render(<FilterBar {...props} values={values} />);
  const rerenderWith = (next: Record<string, string>) => utils.rerender(<FilterBar {...props} values={next} />);
  return { onChange, rerenderWith };
}

const clearAll = () => screen.getByRole("button", { name: "Clear all" });

describe("FilterBar", () => {
  it("labels every control with its visible label", () => {
    renderBar();

    expect(screen.getByLabelText("Actor")).toBeInTheDocument();
    expect(screen.getByRole("combobox", { name: "Action" })).toBeInTheDocument();
    expect(screen.getByLabelText("Target type")).toBeInTheDocument();
    expect(screen.getByLabelText("From")).toBeInTheDocument();
  });

  it("names the bar as a group when it has a label, and has no group otherwise", () => {
    renderBar({}, { label: "Audit filters" });

    const group = screen.getByRole("group", { name: "Audit filters" });
    expect(group).toContainElement(screen.getByLabelText("Actor"));
    expect(group).toContainElement(screen.getByRole("combobox", { name: "Action" }));
  });

  it("has no group when no label is given", () => {
    renderBar();

    expect(screen.queryByRole("group")).not.toBeInTheDocument();
  });

  it("emits typed text only after the pause", () => {
    const { onChange } = renderBar();

    setText(screen.getByLabelText("Actor"), "u1");
    advance(PAUSE_MS / 2);
    expect(onChange).not.toHaveBeenCalled();

    advance(PAUSE_MS / 2);
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith({ actor: "u1" });
    advance(PAUSE_MS);
    expect(onChange).toHaveBeenCalledTimes(1);
  });

  it("two text fields edited within the pause are sent in one change", () => {
    const { onChange } = renderBar();

    setText(screen.getByLabelText("Actor"), "u1");
    setText(screen.getByLabelText("Target type"), "run");
    advance(PAUSE_MS);

    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith({ actor: "u1", targetType: "run" });
  });

  it("a select changed during the pause sends the pending text with it and cancels the pause", () => {
    const { onChange } = renderBar();

    setText(screen.getByLabelText("Actor"), "u1");
    advance(PAUSE_MS / 2);
    chooseAction("run.trigger");

    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenLastCalledWith({ actor: "u1", action: "run.trigger" });
    advance(PAUSE_MS + 50);
    expect(onChange).toHaveBeenCalledTimes(1);
  });

  it("Clear all during the pause cancels the draft and sends an empty map", () => {
    const { onChange } = renderBar();

    setText(screen.getByLabelText("Actor"), "u1");
    fireEvent.click(clearAll());
    advance(PAUSE_MS + 50);

    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith({});
    expect(screen.getByLabelText("Actor")).toHaveValue("");
  });

  it("Clear all is shown only when a filter is set or a draft is pending", () => {
    const { rerenderWith } = renderBar();
    expect(screen.queryByRole("button", { name: "Clear all" })).not.toBeInTheDocument();

    setText(screen.getByLabelText("Actor"), "u");
    expect(clearAll()).toBeInTheDocument();

    advance(PAUSE_MS + 50);
    rerenderWith({});
    expect(screen.queryByRole("button", { name: "Clear all" })).not.toBeInTheDocument();

    rerenderWith({ actor: "u" });
    expect(clearAll()).toBeInTheDocument();
  });

  it("a value changed from outside replaces the draft and is not sent", () => {
    const { onChange, rerenderWith } = renderBar();

    setText(screen.getByLabelText("Actor"), "abc");
    rerenderWith({ actor: "zzz" });

    expect(screen.getByLabelText("Actor")).toHaveValue("zzz");
    advance(PAUSE_MS + 50);
    expect(onChange).not.toHaveBeenCalled();
  });

  it("the bar's own commit does not overwrite a trailing space being typed", () => {
    const { onChange, rerenderWith } = renderBar();

    setText(screen.getByLabelText("Actor"), "foo ");
    advance(PAUSE_MS);
    expect(onChange).toHaveBeenCalledWith({ actor: "foo " });

    // The URL parser trims the value before it comes back.
    rerenderWith({ actor: "foo" });
    expect(screen.getByLabelText("Actor")).toHaveValue("foo ");
  });

  it("a cleared text field is absent from the emitted map, not an empty string", () => {
    const { onChange } = renderBar();

    setText(screen.getByLabelText("Actor"), "u1");
    setText(screen.getByLabelText("Actor"), "");
    advance(PAUSE_MS);

    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith({});
  });

  it("a date typed in the pause is sent with the day as it was typed", () => {
    const { onChange } = renderBar();

    setText(screen.getByLabelText("From"), "2026-11-01");
    advance(PAUSE_MS);

    expect(onChange).toHaveBeenCalledWith({ from: "2026-11-01" });
  });

  it("a date input accepts no year past 9999, so the year stays four digits", () => {
    renderBar();

    expect(screen.getByLabelText("From")).toHaveAttribute("max", "9999-12-31");
    expect(screen.getByLabelText("Actor")).not.toHaveAttribute("max");
  });

  it.each(["0020-01-01", "9999-12-31"])(
    "a date the URL drops (%s) stays in the box, so the year being typed is not wiped",
    (typed) => {
      const { onChange, rerenderWith } = renderBar({ from: "2026-01-01" });

      setText(screen.getByLabelText("From"), typed);
      advance(PAUSE_MS);
      expect(onChange).toHaveBeenCalledWith({ from: typed });

      // The parser drops the date, so the parent writes back no from.
      rerenderWith({});
      expect(screen.getByLabelText("From")).toHaveValue(typed);
    },
  );

  it("Clear all calls onClear instead of onChange when the bar has one", () => {
    const onClear = vi.fn();
    const { onChange } = renderBar({ actor: "u1" }, { onClear });

    fireEvent.click(clearAll());

    expect(onClear).toHaveBeenCalledTimes(1);
    expect(onChange).not.toHaveBeenCalled();
  });

  it("Clear all moves focus to the first control, since the button unmounts", () => {
    renderBar({ actor: "u1" });

    fireEvent.click(clearAll());

    expect(screen.getByLabelText("Actor")).toHaveFocus();
  });

  it("text typed straight after Clear all, before the URL catches up, is kept", () => {
    const { onChange, rerenderWith } = renderBar({ actor: "old" });

    fireEvent.click(clearAll());
    expect(screen.getByLabelText("Actor")).toHaveValue("");
    setText(screen.getByLabelText("Actor"), "x");
    rerenderWith({});

    expect(screen.getByLabelText("Actor")).toHaveValue("x");
    advance(PAUSE_MS);
    expect(onChange).toHaveBeenLastCalledWith({ actor: "x" });
  });

  it("an outside removal of a value that came back from outside is not mistaken for the bar's echo", () => {
    const { onChange, rerenderWith } = renderBar({ actor: "u1" });

    fireEvent.click(clearAll());
    rerenderWith({});
    rerenderWith({ actor: "u1" });
    setText(screen.getByLabelText("Actor"), "u1x");
    rerenderWith({});

    expect(screen.getByLabelText("Actor")).toHaveValue("");
    advance(PAUSE_MS + 50);
    expect(onChange).toHaveBeenCalledTimes(1);
    expect(onChange).toHaveBeenCalledWith({});
  });

  it("a value changed from outside replaces the draft even when the bar never sent that key", () => {
    const { onChange, rerenderWith } = renderBar({ actor: "old" });

    setText(screen.getByLabelText("Actor"), "oldx");
    rerenderWith({});

    expect(screen.getByLabelText("Actor")).toHaveValue("");
    advance(PAUSE_MS + 50);
    expect(onChange).not.toHaveBeenCalled();
  });

  it("Back past a committed text empties the box, because its echo was already used", () => {
    const { rerenderWith } = renderBar();

    setText(screen.getByLabelText("Actor"), "u1");
    advance(PAUSE_MS);
    rerenderWith({ actor: "u1" });
    rerenderWith({});

    expect(screen.getByLabelText("Actor")).toHaveValue("");
  });

  it("a text sent without changing the value leaves no echo behind", () => {
    const { rerenderWith } = renderBar({ actor: "u1" });

    setText(screen.getByLabelText("Actor"), "u1 ");
    advance(PAUSE_MS);
    rerenderWith({});

    expect(screen.getByLabelText("Actor")).toHaveValue("");
  });
});
