import type { Rule } from "./api";

/**
 * Unsaved changes to the rules, held on top of the server's list. Each edit is a cell the user changed from the
 * server, with the state it was changed to. An edit the server already matches is dropped as soon as the server's
 * rules change (pruneEdits), so it cannot come back later.
 */
export type RuleEdit = { rule: Rule; on: boolean };
export type RuleEdits = ReadonlyMap<string, RuleEdit>;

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

/** The edits that still differ from the server's rules. */
export function pruneEdits(serverRules: readonly Rule[], edits: RuleEdits): RuleEdits {
  const next = new Map<string, RuleEdit>();
  for (const [key, edit] of edits) {
    if (edit.on !== hasRule(serverRules, edit.rule)) next.set(key, edit);
  }
  return next;
}

/** The edits without those for projects the options no longer hold, which the server would refuse. */
export function dropEditsForProjectsNotIn(edits: RuleEdits, projectIds: ReadonlySet<string>): RuleEdits {
  const next = new Map<string, RuleEdit>();
  for (const [key, edit] of edits) {
    if (edit.rule.projectId === null || projectIds.has(edit.rule.projectId)) next.set(key, edit);
  }
  return next;
}

/**
 * The list a save sends: every server rule, with the edits applied. Edits for channels that are not in the loaded
 * list are left out. Server rules are never dropped here: a channel another admin just added may not be loaded yet,
 * and its rules must survive the save.
 */
export function draftRules(serverRules: readonly Rule[], edits: RuleEdits, channelIds: ReadonlySet<string>): Rule[] {
  const byKey = new Map<string, Rule>(serverRules.map((rule) => [ruleKey(rule), rule]));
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
