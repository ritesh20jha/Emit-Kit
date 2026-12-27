/** The scopes a token can carry, spelled as the API spells them. */
export type TokenScope = "runs:trigger" | "runs:read" | "specs:read" | "specs:write" | "versions:read";

/** One entry per scope the API accepts, in the order the form shows them. */
export const TOKEN_SCOPES: { value: TokenScope; label: string; help: string }[] = [
  { value: "runs:trigger", label: "Trigger runs", help: "Trigger generation runs" },
  { value: "runs:read", label: "Read runs", help: "Read run status, logs and files" },
  { value: "specs:read", label: "Read specs", help: "Read the API specs of projects" },
  { value: "specs:write", label: "Write specs", help: "Save changes to API specs" },
  { value: "versions:read", label: "Read versions", help: "Read published versions and their outputs" },
];

/** The label for a scope, or the raw value for one this page has no label for. */
export function scopeLabel(value: string): string {
  return TOKEN_SCOPES.find((scope) => scope.value === value)?.label ?? value;
}
