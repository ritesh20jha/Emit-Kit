import { useQuery } from "@tanstack/react-query";
import { Bell } from "lucide-react";
import { useState } from "react";
import { failureFeedback } from "@/lib/api/appError";
import { projectOptionsQuery } from "@/lib/api/projectOptions";
import {
  Button,
  Checkbox,
  EmptyState,
  ErrorState,
  NoAccessState,
  Select,
  type SelectOption,
  Skeleton,
  Table,
  TBody,
  Td,
  Th,
  THead,
  Tr,
} from "@/ui";
import { type Channel, isForbidden, rulesQuery, useSaveRules } from "./api";
import {
  dropEditsForProjectsNotIn,
  draftRules,
  isOn,
  pruneEdits,
  type RuleEdits,
  sameRules,
  toggleEdit,
} from "./ruleDraft";
import { EVENT_LABELS, type RuleEvent } from "./schemas";

/** Radix Select reserves "" for no selection, so "All projects" is a named value that maps to no project. */
const ALL = "all";
const EVENTS = Object.keys(EVENT_LABELS) as RuleEvent[];

export interface RulesMatrixProps {
  orgId: string;
  channels: Channel[];
  /** Opens the page's add dialog from the empty state. */
  onAdd: (opener: HTMLElement) => void;
}

/** Which event goes to which channel, for all projects or one. With no channels there is nothing to route to. */
export function RulesMatrix({ orgId, channels, onAdd }: RulesMatrixProps) {
  if (channels.length === 0) {
    return (
      <EmptyState
        icon={Bell}
        title="No channels to send rules to"
        description="Add a channel to choose who gets each event."
        action={<Button onClick={(event) => onAdd(event.currentTarget)}>Add channel</Button>}
      />
    );
  }
  return <RulesGrid orgId={orgId} channels={channels} />;
}

/** The grid and its save. The rules are read only once there is a channel to show them against. */
function RulesGrid({ orgId, channels }: { orgId: string; channels: Channel[] }) {
  const rules = useQuery(rulesQuery(orgId));
  const projects = useQuery(projectOptionsQuery(orgId));
  const save = useSaveRules(orgId);
  const [scope, setScope] = useState(ALL);
  const [edits, setEdits] = useState<RuleEdits>(new Map());
  // The server list and the option list the state was last adjusted against. Adjusting while rendering, rather than
  // in an effect, means no render ever reads edits the server has already overtaken.
  const [editsFor, setEditsFor] = useState(rules.data);
  const [optionsFor, setOptionsFor] = useState(projects.data);
  if (rules.data !== editsFor) {
    setEditsFor(rules.data);
    setEdits((current) => pruneEdits(rules.data ?? [], current));
  }
  // Only once the options have loaded: while loading, or after a failed refetch, nothing is dropped.
  if (projects.isSuccess && projects.data !== optionsFor) {
    setOptionsFor(projects.data);
    const projectIds = new Set(projects.data.map((project) => project.id));
    if (scope !== ALL && !projectIds.has(scope)) setScope(ALL);
    setEdits((current) => dropEditsForProjectsNotIn(current, projectIds));
  }

  const scopeProject = scope === ALL ? null : scope;
  const serverRules = rules.data ?? [];
  const draft = draftRules(serverRules, edits, new Set(channels.map((channel) => channel.id)));
  const dirty = !sameRules(draft, serverRules);
  const saving = save.isPending;

  if (rules.isPending) return <RulesSkeleton />;
  if (isForbidden(rules.error)) return <NoAccessState action="manage notification channels" />;
  if (rules.data === undefined) {
    return <ErrorState error={failureFeedback(rules.error)} onRetry={() => void rules.refetch()} />;
  }

  const scopeOptions: SelectOption[] = [
    { value: ALL, label: "All projects" },
    ...(projects.data ?? []).map((project) => ({ value: project.id, label: project.repoFullName })),
  ];

  function toggle(event: RuleEvent, channelId: string) {
    setEdits((current) => toggleEdit(serverRules, current, { event, projectId: scopeProject, channelId }));
  }

  function saveRules() {
    if (saving || !dirty) return;
    // Cleared only once the server has the list, so a failed save keeps the user's choices.
    save.mutate(draft, { onSuccess: () => setEdits(new Map()) });
  }

  return (
    <div className="flex min-w-0 flex-col gap-3">
      <div className="flex flex-wrap items-center gap-3">
        <Select aria-label="Rules scope" options={scopeOptions} value={scope} onValueChange={setScope} />
        {projects.isError && (
          <div className="flex items-center gap-2 text-sm text-fg-muted">
            <span role="status">Couldn&apos;t load projects.</span>
            <Button variant="secondary" size="sm" onClick={() => void projects.refetch()}>
              Retry loading projects
            </Button>
          </div>
        )}
      </div>
      {scopeProject !== null && <p className="text-sm text-fg-muted">Rules for all projects also apply.</p>}
      <Table label="Notification rules">
        <THead>
          <Tr>
            <Th>Event</Th>
            {channels.map((channel) => (
              <Th key={channel.id} className="min-w-32 max-w-48 font-sans text-sm normal-case tracking-normal wrap-anywhere whitespace-normal text-fg">
                {channel.name}
                {!channel.enabled && <span className="block text-xs font-normal text-fg-muted">Disabled</span>}
              </Th>
            ))}
          </Tr>
        </THead>
        <TBody>
          {EVENTS.map((event) => (
            <Tr key={event}>
              <Th scope="row" className="font-sans text-sm font-medium normal-case tracking-normal whitespace-nowrap text-fg">
                {EVENT_LABELS[event]}
              </Th>
              {channels.map((channel) => (
                <Td key={channel.id}>
                  <Checkbox
                    aria-label={`${EVENT_LABELS[event]} via ${channel.name}`}
                    checked={isOn(serverRules, edits, { event, projectId: scopeProject, channelId: channel.id })}
                    disabled={saving}
                    onCheckedChange={() => toggle(event, channel.id)}
                  />
                </Td>
              ))}
            </Tr>
          ))}
        </TBody>
      </Table>
      <div className="flex justify-end">
        {/* aria-disabled, not disabled: a native disabled button drops focus after a save. */}
        <Button
          loading={saving}
          aria-disabled={saving || !dirty || undefined}
          className={!dirty ? "aria-disabled:pointer-events-none aria-disabled:opacity-50" : undefined}
          onClick={saveRules}
        >
          Save rules
        </Button>
      </div>
    </div>
  );
}

function RulesSkeleton() {
  return (
    <div aria-busy="true" className="flex flex-col gap-2">
      <span className="sr-only">Loading notification rules…</span>
      {[0, 1, 2].map((index) => (
        <Skeleton key={index} className="h-10" />
      ))}
    </div>
  );
}
