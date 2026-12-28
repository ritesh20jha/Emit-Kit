import { z } from "zod";
import type { components } from "@/lib/api/generated/schema";
import type { Channel } from "./api";

export type ChannelKind = components["schemas"]["NotificationChannelKind"];
export type RuleEvent = components["schemas"]["RuleDto"]["event"];

export const CHANNEL_KIND_LABEL: Record<ChannelKind, string> = {
  EMAIL: "Email",
  SLACK: "Slack",
  DISCORD: "Discord",
};

/** The rule events, in the order the rules matrix lists them. */
export const EVENT_LABELS: Record<RuleEvent, string> = {
  RUN_FAILED: "Run failed",
  RUN_SUCCEEDED: "Run succeeded",
  PR_OPENED: "Pull request opened",
  RELEASE_TAGGED: "Release tagged",
  APPROVAL_REQUIRED: "Approval required",
  PUBLISH_FAILED: "Publish failed",
  PUBLISH_SUCCEEDED: "Publish succeeded",
};

const NAME_MAX = 255;
const ADDRESS_MAX = 10;
/** One address, as the server checks it (NotificationTargets). */
const EMAIL_ADDRESS = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
/** The characters a webhook URL may use after the host, as the server accepts them: RFC 3986, with no spaces. */
const WEBHOOK_TEXT = /^[A-Za-z0-9\-._~!$&'()*+,;=:@%/?]+$/;

const WEBHOOK_RULES = {
  SLACK: {
    host: "hooks.slack.com",
    prefix: "/services/",
    placeholder: "https://hooks.slack.com/services/…",
    message: "Enter a Slack webhook URL that starts with https://hooks.slack.com/services/.",
  },
  DISCORD: {
    host: "discord.com",
    prefix: "/api/webhooks/",
    placeholder: "https://discord.com/api/webhooks/…",
    message: "Enter a Discord webhook URL that starts with https://discord.com/api/webhooks/.",
  },
} as const;

export const WEBHOOK_HELP = "Kept secret. The URL is not shown again once it is saved.";

const EMAIL_MESSAGE = "Enter valid email addresses, separated by commas.";
const EMAIL_COUNT_MESSAGE = "Use at most 10 addresses.";
const EMAIL_REQUIRED = "Enter at least one email address.";
const WEBHOOK_REQUIRED = "Enter the webhook URL.";

/**
 * The address list as the server stores it: each part trimmed and the parts joined with commas. Empty parts are left
 * for the address check to refuse.
 */
function normaliseEmails(target: string): string {
  return target
    .split(",")
    .map((address) => address.trim())
    .join(",");
}

function emailProblem(target: string): string | null {
  const addresses = target.split(",").map((address) => address.trim());
  if (addresses.length > ADDRESS_MAX) return EMAIL_COUNT_MESSAGE;
  return addresses.every((address) => EMAIL_ADDRESS.test(address)) ? null : EMAIL_MESSAGE;
}

/**
 * The server's webhook rule: https on the exact host, with no user info or port, under the path prefix with something
 * after it, and no "." or ".." segment. The server checks the decoded path, so an encoded slash cannot hide a segment.
 * Non-ASCII is refused before any case folding, because toLowerCase maps some characters (the Kelvin sign) onto ASCII.
 */
function isWebhookUrl(text: string, host: string, prefix: string): boolean {
  if (!/^[\x21-\x7e]+$/.test(text)) return false;
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    return false;
  }
  // The raw authority is checked too: the parser drops a default port, and it would hide user info in the host.
  const authority = /^https:\/\/([^/?#]*)/i.exec(text)?.[1] ?? "";
  if (url.protocol !== "https:" || authority.toLowerCase() !== host) return false;
  const rest = text.slice("https://".length + authority.length);
  // java.net.URI refuses a % that is not two hex digits anywhere in the URL, so the query is checked too.
  if (!WEBHOOK_TEXT.test(rest) || /%(?![0-9A-Fa-f]{2})/.test(rest)) return false;
  const path = decodePath(rest.split("?")[0] ?? "");
  if (path === null || !path.startsWith(prefix) || path.length === prefix.length) return false;
  return path.split("/").every((segment) => segment !== "." && segment !== "..");
}

/** The path with its percent-encoding removed, or null when the encoding is malformed or holds a control character. */
function decodePath(path: string): string | null {
  let decoded: string;
  try {
    decoded = decodeURIComponent(path);
  } catch {
    return null;
  }
  const hasControl = [...decoded].some((char) => char.charCodeAt(0) < 0x20 || char.charCodeAt(0) === 0x7f);
  return hasControl ? null : decoded;
}

/** The message for a target that is empty or wrong for its kind, or null when it is fine. */
function targetProblem(kind: ChannelKind, target: string | null, editing: boolean): string | null {
  const required = kind === "EMAIL" ? EMAIL_REQUIRED : WEBHOOK_REQUIRED;
  // null is "keep the stored webhook" on edit. On add, and for an email list, it is missing.
  if (target === null) return editing && kind !== "EMAIL" ? null : required;
  if (target.trim() === "") return required;
  if (kind === "EMAIL") return emailProblem(target);
  const rule = WEBHOOK_RULES[kind];
  return isWebhookUrl(target.trim(), rule.host, rule.prefix) ? null : rule.message;
}

/**
 * The channel form's rules. Editing checks the target only when it is replaced: an email list is always sent back
 * with the form, and a webhook is null unless Replace was used.
 */
export function channelSchema(stored?: Channel) {
  return z
    .object({
      kind: z.enum(["EMAIL", "SLACK", "DISCORD"]),
      name: z.string().trim().min(1, "Enter a name.").max(NAME_MAX, `Use at most ${NAME_MAX} characters.`),
      enabled: z.boolean(),
      /** The address list for EMAIL. For SLACK and DISCORD, the new URL, or null to keep the stored one. */
      target: z.string().nullable(),
    })
    .superRefine((value, ctx) => {
      const problem = targetProblem(value.kind, value.target, stored !== undefined);
      if (problem) ctx.addIssue({ code: "custom", path: ["target"], message: problem });
    });
}

export type ChannelFormValues = z.infer<ReturnType<typeof channelSchema>>;

/** The form's starting values for a new channel. */
export const ADD_CHANNEL_VALUES: ChannelFormValues = { kind: "EMAIL", name: "", enabled: true, target: "" };

/** The form's starting values for a stored channel. A webhook starts with no replacement typed. */
export function channelToValues(channel: Channel): ChannelFormValues {
  return {
    kind: channel.kind,
    name: channel.name,
    enabled: channel.enabled,
    target: channel.kind === "EMAIL" ? channel.target : null,
  };
}

/** The target as the server stores it: an address list normalised, or a webhook URL trimmed. */
function storedTarget(kind: ChannelKind, target: string): string {
  return kind === "EMAIL" ? normaliseEmails(target) : target.trim();
}

/** The POST body for a new channel. */
export function toCreateRequest(values: ChannelFormValues): components["schemas"]["ChannelRequest"] {
  return {
    kind: values.kind,
    name: values.name,
    target: storedTarget(values.kind, values.target ?? ""),
    enabled: values.enabled,
  };
}

/**
 * The PATCH body: only the fields that differ from the stored channel. An empty object means nothing changed, so no
 * request is sent. A webhook is sent only when a new URL was typed.
 */
export function toPatchRequest(values: ChannelFormValues, stored: Channel): components["schemas"]["ChannelPatchRequest"] {
  const patch: components["schemas"]["ChannelPatchRequest"] = {};
  if (values.name !== stored.name) patch.name = values.name;
  if (values.enabled !== stored.enabled) patch.enabled = values.enabled;
  if (stored.kind === "EMAIL") {
    const target = normaliseEmails(values.target ?? "");
    if (target !== normaliseEmails(stored.target)) patch.target = target;
  } else if (values.target !== null) {
    patch.target = values.target.trim();
  }
  return patch;
}

export const WEBHOOK_PLACEHOLDER: Record<"SLACK" | "DISCORD", string> = {
  SLACK: WEBHOOK_RULES.SLACK.placeholder,
  DISCORD: WEBHOOK_RULES.DISCORD.placeholder,
};

export const WEBHOOK_LABEL = "Webhook URL";
export const EMAIL_LABEL = "Email addresses";
