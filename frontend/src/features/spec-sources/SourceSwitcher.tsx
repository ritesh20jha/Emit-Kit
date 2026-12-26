import { useQuery } from "@tanstack/react-query";
import { Button, Select, Skeleton } from "@/ui";
import { specSourcesQuery } from "./api";
import { useMultiSpec } from "./useSourceSelection";

export interface SourceSwitcherProps {
  projectId: string;
  /** The selected source's slug. */
  value: string;
  onChange: (slug: string) => void;
}

/** The project header's source picker. Hidden unless MULTI_SPEC is on and the project has more than one source. */
export function SourceSwitcher({ projectId, value, onChange }: SourceSwitcherProps) {
  const flag = useMultiSpec(projectId);
  const sources = useQuery({ ...specSourcesQuery(projectId), enabled: flag.status === "on" });
  if (flag.status !== "on") return null;
  if (sources.isPending) {
    return (
      <div aria-busy="true" className="w-40">
        <span className="sr-only">Loading the spec sources…</span>
        <Skeleton className="h-8" />
      </div>
    );
  }
  if (sources.data === undefined) {
    return (
      <div role="alert" className="flex items-center gap-2 text-sm text-fg-muted">
        <span>Spec sources could not be loaded.</span>
        <Button size="sm" variant="secondary" onClick={() => void sources.refetch()}>
          Retry
        </Button>
      </div>
    );
  }
  if (sources.data.length < 2) return null;
  return (
    <Select
      aria-label="Spec source"
      options={sources.data.map((source) => ({ value: source.slug, label: source.name }))}
      value={value}
      onValueChange={onChange}
    />
  );
}
