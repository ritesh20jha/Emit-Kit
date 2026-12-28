import { act, render, screen, waitFor, within } from "@testing-library/react";
import userEvent, { PointerEventsCheckLevel } from "@testing-library/user-event";
import { createRef, type ComponentProps } from "react";
import type { MockInstance } from "vitest";
import { Button } from "./Button";
import { CopyOnceDialog } from "./CopyOnceDialog";

// Any console output fails the test: Radix and React warnings must not reach the test log.
let consoleSpies: MockInstance[] = [];
beforeEach(() => {
  consoleSpies = [vi.spyOn(console, "error"), vi.spyOn(console, "warn")];
});
afterEach(() => {
  for (const spy of consoleSpies) {
    expect(spy).not.toHaveBeenCalled();
    spy.mockRestore();
  }
});

// Radix sets pointer-events: none on the page behind a modal; user-event would refuse to click through it.
const clickThroughPage = { pointerEventsCheck: PointerEventsCheckLevel.Never };

const VALUE = "emk_example_123";

const props = {
  open: true,
  value: VALUE,
  title: "New API token",
  description: "Copy it now. It is shown only once.",
};

function renderDialog(overrides: Partial<ComponentProps<typeof CopyOnceDialog>> = {}) {
  const onClose = vi.fn();
  const view = render(
    <>
      <CopyOnceDialog {...props} onClose={onClose} {...overrides} />
      <Button variant="ghost">Page behind</Button>
    </>,
  );
  return { ...view, onClose };
}

test("shows the value once in a read-only field", async () => {
  renderDialog();

  const field = screen.getByRole("textbox", { name: "Value" });
  expect(field).toHaveValue(VALUE);
  expect(field).toHaveAttribute("readonly");
  expect(field).toHaveClass("font-mono");
  expect(screen.getAllByDisplayValue(VALUE)).toHaveLength(1);
  expect(screen.getByText("You won't be able to see it again.")).toBeInTheDocument();
  expect(field).toHaveAccessibleDescription("You won't be able to see it again.");
});

test("focusing the field selects the value", async () => {
  renderDialog();

  // Collapse the selection and leave, so the next focus is the only thing that can select the text.
  const field = screen.getByRole("textbox", { name: "Value" }) as HTMLInputElement;
  act(() => {
    field.setSelectionRange(3, 3);
    field.blur();
  });
  act(() => field.focus());
  expect(field).toHaveFocus();
  expect(field.selectionStart).toBe(0);
  expect(field.selectionEnd).toBe(VALUE.length);
});

test("copy button writes the value to the clipboard and confirms", async () => {
  const user = userEvent.setup();
  renderDialog();

  await user.click(screen.getByRole("button", { name: "Copy" }));

  expect(await navigator.clipboard.readText()).toBe(VALUE);
  await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("Copied"));
});

test("close requires the I've copied it action", async () => {
  const user = userEvent.setup(clickThroughPage);
  const { onClose } = renderDialog();
  const dialog = screen.getByRole("dialog", { name: "New API token" });

  await user.keyboard("{Escape}");
  await user.click(screen.getByRole("button", { name: "Page behind", hidden: true }));
  expect(onClose).not.toHaveBeenCalled();
  expect(dialog).toBeInTheDocument();
  expect(screen.queryByRole("button", { name: "Close" })).not.toBeInTheDocument();

  await user.click(within(dialog).getByRole("button", { name: "I've copied it" }));
  expect(onClose).toHaveBeenCalledTimes(1);
});

test("closing clears the value from the DOM", async () => {
  const { rerender, onClose } = renderDialog();
  expect(screen.getAllByDisplayValue(VALUE)).toHaveLength(1);

  rerender(
    <>
      <CopyOnceDialog {...props} open={false} onClose={onClose} />
      <Button variant="ghost">Page behind</Button>
    </>,
  );

  expect(screen.queryByDisplayValue(VALUE)).not.toBeInTheDocument();
  expect(document.body).not.toHaveTextContent(VALUE);
});

test("nothing is written to localStorage or sessionStorage", async () => {
  const user = userEvent.setup();
  const setItem = vi.spyOn(Storage.prototype, "setItem");
  const { rerender, onClose } = renderDialog();

  await user.click(screen.getByRole("button", { name: "Copy" }));
  await user.click(screen.getByRole("button", { name: "I've copied it" }));
  rerender(
    <>
      <CopyOnceDialog {...props} open={false} onClose={onClose} />
      <Button variant="ghost">Page behind</Button>
    </>,
  );

  expect(setItem).not.toHaveBeenCalled();
  expect(localStorage.length).toBe(0);
  expect(sessionStorage.length).toBe(0);
  setItem.mockRestore();
});

test("returns focus to returnFocusRef when it closes", async () => {
  const returnFocusRef = createRef<HTMLButtonElement>();
  const onClose = vi.fn();
  const opener = <button ref={returnFocusRef}>Opener</button>;
  const view = render(
    <>
      {opener}
      <CopyOnceDialog {...props} onClose={onClose} returnFocusRef={returnFocusRef} />
    </>,
  );
  await waitFor(() => expect(screen.getByRole("textbox", { name: "Value" })).toHaveFocus());

  view.rerender(
    <>
      {opener}
      <CopyOnceDialog {...props} open={false} onClose={onClose} returnFocusRef={returnFocusRef} />
    </>,
  );

  await waitFor(() => expect(screen.getByText("Opener")).toHaveFocus());
});
