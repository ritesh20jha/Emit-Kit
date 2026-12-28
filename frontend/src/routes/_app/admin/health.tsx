import { createFileRoute, notFound } from "@tanstack/react-router";
import { HealthPage } from "@/features/admin-health";
import { meQuery } from "@/lib/auth/session";

/**
 * The operator health page. Only platform admins with OPS_HEALTH on see it. Everyone else gets the 404 page, so the
 * route does not reveal that it exists.
 */
export const Route = createFileRoute("/_app/admin/health")({
  beforeLoad: async ({ context }) => {
    const me = await context.queryClient.ensureQueryData(meQuery);
    if (!me.isPlatformAdmin || !me.features.includes("OPS_HEALTH")) throw notFound();
  },
  component: HealthRoute,
});

function HealthRoute() {
  return <HealthPage />;
}
