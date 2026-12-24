import { type StepName, STEP_LABELS } from "@/features/run-logs";
import { runStatusColor, seriesColor } from "@/ui";
import { type AnalyticsDay, tint } from "./shared";

/** Pipeline order. STEP_LABELS is exhaustive and listed in that order. */
export const STEP_ORDER = Object.keys(STEP_LABELS) as StepName[];

/** Every unknown step key gets this one colour: neutral, lightened more than the known tints. */
const UNKNOWN_STEP_COLOR = tint(runStatusColor("CANCELLED"), 25);

export interface StepSeries {
  /** Safe chart key. A step name from a newer backend may contain dots, which Recharts reads as a path. */
  key: string;
  /** The key in stepP95Ms. */
  step: string;
  label: string;
  color: string;
}

/** A step's colour from its fixed StepName position. The first six are the series palette, the rest a lighter mix. */
export function stepColor(position: number): string {
  return position < 6 ? seriesColor(position) : tint(seriesColor(position));
}

/** The steps present in the range: known steps in pipeline order, then unknown keys in first-seen order. */
export function stepSeries(days: AnalyticsDay[]): StepSeries[] {
  const seen = new Set(days.flatMap((day) => Object.keys(day.stepP95Ms)));
  const known = STEP_ORDER.filter((step) => seen.has(step)).map((step) => ({
    step,
    label: STEP_LABELS[step],
    color: stepColor(STEP_ORDER.indexOf(step)),
  }));
  const unknown = [...seen]
    .filter((step) => !Object.hasOwn(STEP_LABELS, step))
    .map((step) => ({ step, label: step, color: UNKNOWN_STEP_COLOR }));
  return [...known, ...unknown].map((series, index) => ({ ...series, key: `s${index}` }));
}
