import { Select, type SelectOption } from "@/ui";
import type { Role } from "./api";

/** Keyed by Role, so a role added to the API fails to compile here until it gets an option. */
const ROLE_LABELS: Record<Role, string> = { ADMIN: "ADMIN", EDITOR: "EDITOR", VIEWER: "VIEWER" };
const ROLE_OPTIONS: SelectOption[] = (Object.keys(ROLE_LABELS) as Role[]).map((role) => ({
  value: role,
  label: ROLE_LABELS[role],
}));

export interface RoleSelectProps {
  /** The member's login. Given for a member row, which names the select after it. */
  login?: string;
  role?: Role;
  onChange?: (role: Role) => void;
}

/**
 * Role picker. A member row passes its login, role and onChange. Inside a FormField it takes none of them: the field
 * supplies the value, and the form label names the select.
 */
export function RoleSelect({ login, role, onChange }: RoleSelectProps) {
  return (
    <Select
      aria-label={login === undefined ? undefined : `Role for ${login}`}
      options={ROLE_OPTIONS}
      value={role}
      onValueChange={onChange && ((next) => onChange(next as Role))}
      className="w-28"
    />
  );
}
