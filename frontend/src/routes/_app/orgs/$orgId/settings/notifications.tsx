import { createFileRoute } from "@tanstack/react-router";
import { NotificationSettingsPage } from "@/features/notification-settings/NotificationSettingsPage";

/** Notification channels and rules. Rendered inside the settings layout. */
export const Route = createFileRoute("/_app/orgs/$orgId/settings/notifications")({
  component: NotificationsRoute,
});

function NotificationsRoute() {
  const { orgId } = Route.useParams();
  // Keyed by org: a switch changes only the params, and the page's state must not carry into the new org.
  return <NotificationSettingsPage key={orgId} orgId={orgId} />;
}
