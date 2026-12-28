import type { components } from "@/lib/api/generated/schema";

export type ChannelKind = components["schemas"]["NotificationChannelKind"];

export const CHANNEL_KIND_LABEL: Record<ChannelKind, string> = {
  EMAIL: "Email",
  SLACK: "Slack",
  DISCORD: "Discord",
};
