import type { Rule } from "./api";

/**
 * Unsaved changes to the rules, held on top of the server's list. Each edit is a cell the user changed from the server,
 * with the state it was changed to. An edit that would match the server is dropped, so the map holds real changes only.
 */
export type RuleEdits = ReadonlyMap<string, { rule: Rule; on: boolean }>;

export function ruleKey(rule: Rule): string {
  return JSON.stringify([rule.event, rule.projectId, rule.channelId]);
}

export function hasRule(serverRules: readonly Rule[], rule: Rule): boolean {
  const key = ruleKey(rule);
  return serverRules.some((candidate) => ruleKey(candidate) === key);
}

/** Whether a cell is on: the user's choice when there is one, otherwise the server's. */
export function isOn(serverRules: readonly Rule[], edits: RuleEdits, rule: Rule): boolean {
  return edits.get(ruleKey(rule))?.on ?? hasRule(serverRules, rule);
}

/** The edits after one cell is flipped. */
export function toggleEdit(serverRules: readonly Rule[], edits: RuleEdits, rule: Rule): RuleEdits {
  const next = new Map(edits);
  const key = ruleKey(rule);
  const wanted = !isOn(serverRules, edits, rule);
  if (wanted === hasRule(serverRules, rule)) next.delete(key);
  else next.set(key, { rule, on: wanted });
  return next;
}

/**
 * The list a save sends: the server's rules with the edits applied, and only for channels that still exist. Reading
 * the server again therefore cannot resend stale rules, and a deleted channel's rules are not sent.
 */
export function draftRules(serverRules: readonly Rule[], edits: RuleEdits, channelIds: ReadonlySet<string>): Rule[] {
  const byKey = new Map<string, Rule>();
  for (const rule of serverRules) {
    if (channelIds.has(rule.channelId)) byKey.set(ruleKey(rule), rule);
  }
  for (const [key, edit] of edits) {
    if (!channelIds.has(edit.rule.channelId)) continue;
    if (edit.on) byKey.set(key, edit.rule);
    else byKey.delete(key);
  }
  return [...byKey.values()];
}

/** Whether two rule lists hold the same rules, in any order. */
export function sameRules(a: readonly Rule[], b: readonly Rule[]): boolean {
  const keys = new Set(a.map(ruleKey));
  return keys.size === b.length && b.every((rule) => keys.has(ruleKey(rule)));
}
