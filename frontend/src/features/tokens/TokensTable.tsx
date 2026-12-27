import type { ReactNode } from "react";
import { cn } from "@/lib/utils/cn";
import { formatDate } from "@/lib/utils/dates";
import { Badge, Button, type ResponsiveColumn, ResponsiveTable } from "@/ui";
import { type Token, tokenPrefixLabel } from "./api";
import { scopeLabel } from "./scopes";

export interface TokensTableProps {
  tokens: Token[];
  /** Asks for a revoke. The opener is the Revoke button clicked, so focus can return to it on cancel. */
  onRevoke: (token: Token, opener: HTMLButtonElement) => void;
}

/** The org's tokens: a table from 768 px, cards below. Only the facts are shown, never a token's value. */
export function TokensTable({ tokens, onRevoke }: TokensTableProps) {
  // The label starts with the visible word and names the token, so each button says which token it revokes.
  const revoke = (token: Token) => (
    <Button
      variant="ghost"
      size="sm"
      aria-label={`Revoke ${token.name}`}
      onClick={(event) => onRevoke(token, event.currentTarget)}
    >
      Revoke
    </Button>
  );
  const columns: ResponsiveColumn<Token>[] = [
    { key: "name", header: "Name", cell: (token) => <NameCell name={token.name} /> },
    { key: "prefix", header: "Prefix", cell: (token) => <PrefixLabel prefix={token.prefix} /> },
    { key: "scopes", header: "Scopes", cell: (token) => <ScopeBadges scopes={token.scopes} /> },
    { key: "lastUsed", header: "Last used", cell: (token) => <DateOrEmpty iso={token.lastUsedAt} empty="Never" /> },
    { key: "expires", header: "Expires", cell: (token) => <DateOrEmpty iso={token.expiresAt} empty="No expiry" /> },
    { key: "actions", header: <span className="sr-only">Actions</span>, cell: revoke },
  ];

  return (
    <ResponsiveTable
      label="API tokens"
      columns={columns}
      rows={tokens}
      rowKey={(token) => token.id}
      renderCard={(token) => (
        <div className="flex flex-col gap-2">
          <span className="min-w-0 font-medium break-words text-fg">{token.name}</span>
          <CardLine label="Prefix">
            <PrefixLabel prefix={token.prefix} />
          </CardLine>
          <CardLine label="Scopes">
            <ScopeBadges scopes={token.scopes} className="justify-end" />
          </CardLine>
          <CardLine label="Last used">
            <DateOrEmpty iso={token.lastUsedAt} empty="Never" />
          </CardLine>
          <CardLine label="Expires">
            <DateOrEmpty iso={token.expiresAt} empty="No expiry" />
          </CardLine>
          <div className="flex justify-end">{revoke(token)}</div>
        </div>
      )}
    />
  );
}

function CardLine({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex items-center justify-between gap-2 text-sm">
      <span className="text-fg-muted">{label}</span>
      <span className="min-w-0 text-right">{children}</span>
    </div>
  );
}

/** An unbroken long name wraps. The minimum width keeps ordinary words whole when the table is narrow. */
function NameCell({ name }: { name: string }) {
  return <span className="block min-w-32 font-medium wrap-anywhere">{name}</span>;
}

/** The prefix is the only part of a token the list API returns. The secret part is never in the list. */
function PrefixLabel({ prefix }: { prefix: string }) {
  return <code className="font-mono text-xs text-fg-muted">{tokenPrefixLabel(prefix)}</code>;
}

function ScopeBadges({ scopes, className }: { scopes: string[]; className?: string }) {
  return (
    <span className={cn("inline-flex flex-wrap gap-1", className)}>
      {scopes.map((scope) => (
        <Badge key={scope}>{scopeLabel(scope)}</Badge>
      ))}
    </span>
  );
}

function DateOrEmpty({ iso, empty }: { iso: string | null; empty: string }) {
  if (iso === null) return <span className="text-fg-muted">{empty}</span>;
  return <time dateTime={iso}>{formatDate(iso)}</time>;
}
