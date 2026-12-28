import { PageHeader } from "@/ui";

/** The operator health page. The route guard lets only platform admins with OPS_HEALTH on reach it. */
export function HealthPage() {
  return (
    <div className="flex flex-col gap-6">
      <PageHeader title="Health" description="Refreshes every 10 seconds." />
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2 [&>*]:min-w-0" />
    </div>
  );
}
