import { Controller, useFormContext } from "react-hook-form";
import { Panel } from "@/features/projects";
import type { FeatureFlag } from "@/lib/features";
import { FormField, Input } from "@/ui";
import { CheckGroup } from "../CheckGroup";
import { type ConfigValues, choices, OUTPUT_FLAGS, OUTPUT_KINDS, OUTPUT_LABELS } from "../schema";

/** What to generate, and where the files go. A flagged output is listed only while its flag is on or it is selected. */
export function OutputsSection({ flags }: { flags: ReadonlySet<FeatureFlag> }) {
  const { control } = useFormContext<ConfigValues>();
  return (
    <Panel title="Outputs">
      <Controller
        control={control}
        name="outputs"
        render={({ field, fieldState }) => (
          <CheckGroup
            legend="Outputs"
            choices={choices(
              OUTPUT_KINDS.filter((kind) => {
                const flag = OUTPUT_FLAGS[kind];
                return flag === undefined || flags.has(flag) || field.value.includes(kind);
              }),
              OUTPUT_LABELS,
            )}
            value={field.value}
            onChange={field.onChange}
            error={fieldState.error?.message}
          />
        )}
      />
      <FormField
        name="outputDir"
        label="Output directory"
        description="Relative to the repository root. Ends with a slash, such as generated/."
      >
        <Input className="font-mono" />
      </FormField>
    </Panel>
  );
}
