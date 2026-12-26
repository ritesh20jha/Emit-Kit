import { useEffect, useEffectEvent, useId, useRef, useState } from "react";
import { Button } from "./Button";
import { Input } from "./Input";
import { Label } from "./Label";
import { Select } from "./Select";

/** Quiet time after the last edit before the text and date fields are sent. */
const DEBOUNCE_MS = 300;

export interface FilterOption {
  /** Must not be empty: Radix reserves "" for "no selection". */
  value: string;
  label: string;
}

export interface FilterField {
  key: string;
  label: string;
  kind: "text" | "select" | "date";
  options?: FilterOption[];
  /** Shown by a select with no value, for the option that means "no filter". */
  placeholder?: string;
}

export interface FilterBarProps {
  fields: FilterField[];
  /** The committed values. A key that is absent or empty is an unset field. */
  values: Record<string, string>;
  /** Sends the whole map: the committed values, every pending draft and the change just made. */
  onChange: (next: Record<string, string>) => void;
  /** Called by Clear all instead of onChange({}), so the parent can tell a clear from an emptied field. */
  onClear?: () => void;
}

/** A row of filters. Text and date fields send after a pause; a select sends at once, together with any pending text. */
export function FilterBar({ fields, values, onChange, onClear }: FilterBarProps) {
  // What the text and date boxes show. A key the URL did not change from outside keeps what was typed.
  const [typed, setTyped] = useState<Record<string, string>>({});
  // Typed text not yet sent. One draft and one pause for every text and date field.
  const [draft, setDraft] = useState<Record<string, string>>({});
  // The text last sent per key. An echo of our own write is told apart from a change made elsewhere.
  const sent = useRef<Record<string, string>>({});
  const previous = useRef(values);
  const bar = useRef<HTMLDivElement>(null);

  // A change is our own echo only for a key we sent. The URL trims text, so the echo may differ only by its spaces.
  useEffect(() => {
    const before = previous.current;
    previous.current = values;
    const outside = Object.keys({ ...before, ...values }).filter((key) => {
      if ((before[key] ?? "") === (values[key] ?? "")) return false;
      const sentText = sent.current[key];
      return !(sentText !== undefined && (values[key] ?? "").trim() === sentText.trim());
    });
    if (outside.length === 0) return;
    // A key changed from outside has no echo left to match, so its next change from outside is not an echo either.
    sent.current = omit(sent.current, outside);
    setTyped((current) => omit(current, outside));
    setDraft((current) => omit(current, outside));
  }, [values]);

  // Reads the latest values when the pause ends, so a change made from outside during the pause is not overwritten.
  const flush = useEffectEvent(() => send({}));
  useEffect(() => {
    if (Object.keys(draft).length === 0) return;
    const timer = window.setTimeout(() => flush(), DEBOUNCE_MS);
    return () => window.clearTimeout(timer);
  }, [draft]);

  function send(change: Record<string, string>) {
    const next = withoutEmpty({ ...values, ...draft, ...change });
    sent.current = { ...sent.current, ...draft };
    setDraft({});
    onChange(next);
  }

  function edit(key: string, text: string) {
    setTyped((current) => ({ ...current, [key]: text }));
    setDraft((current) => ({ ...current, [key]: text }));
  }

  function clearAll() {
    // Every field reads empty at once, and the cleared keys count as sent, so the URL's echo of the clear is not an outside change.
    const cleared = Object.fromEntries(fields.map((field) => [field.key, ""]));
    setTyped(cleared);
    setDraft({});
    sent.current = { ...sent.current, ...cleared };
    // The button unmounts with the filters, so focus moves to the first control first.
    bar.current?.querySelector<HTMLElement>("input, button")?.focus();
    if (onClear) onClear();
    else onChange({});
  }

  const hasValue = fields.some((field) => (values[field.key] ?? "").trim() !== "");
  const hasDraft = Object.keys(draft).length > 0;

  return (
    <div ref={bar} className="flex flex-wrap items-end gap-3">
      {fields.map((field) => (
        <FilterControl
          key={field.key}
          field={field}
          value={typed[field.key] ?? values[field.key] ?? ""}
          onText={(text) => edit(field.key, text)}
          onSelect={(value) => send({ [field.key]: value })}
        />
      ))}
      {(hasValue || hasDraft) && (
        <Button variant="ghost" size="sm" onClick={clearAll}>
          Clear all
        </Button>
      )}
    </div>
  );
}

interface FilterControlProps {
  field: FilterField;
  value: string;
  onText: (text: string) => void;
  onSelect: (value: string) => void;
}

function FilterControl({ field, value, onText, onSelect }: FilterControlProps) {
  const id = useId();
  return (
    <div className="flex flex-col gap-1">
      <Label htmlFor={id} className="text-xs text-fg-muted">
        {field.label}
      </Label>
      {field.kind === "select" ? (
        <Select
          id={id}
          options={field.options ?? []}
          value={value}
          placeholder={field.placeholder}
          onValueChange={onSelect}
        />
      ) : (
        <Input
          id={id}
          type={field.kind === "date" ? "date" : "text"}
          className="w-44"
          value={value}
          onChange={(event) => onText(event.target.value)}
        />
      )}
    </div>
  );
}

function omit(map: Record<string, string>, keys: string[]): Record<string, string> {
  return Object.fromEntries(Object.entries(map).filter(([key]) => !keys.includes(key)));
}

/** Unset fields are absent from the map, never "". */
function withoutEmpty(map: Record<string, string>): Record<string, string> {
  return Object.fromEntries(Object.entries(map).filter(([, value]) => value.trim() !== ""));
}
