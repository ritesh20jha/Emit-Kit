import { Controller, useFormContext } from "react-hook-form";
import { Panel } from "@/features/projects";
import { Checkbox } from "@/ui";
import type { ConfigValues } from "../schema";

/** Whether the generated SDK comes with tests. Shown only while SDK_TESTS is on and the SDK output is selected. */
export function TestsSection() {
  const { control } = useFormContext<ConfigValues>();
  return (
    <Panel title="SDK tests">
      <Controller
        control={control}
        name="generateTests"
        render={({ field }) => (
          <label className="flex items-center gap-2 text-sm text-fg">
            <Checkbox checked={field.value} onCheckedChange={(checked) => field.onChange(checked === true)} />
            Generate SDK tests
          </label>
        )}
      />
    </Panel>
  );
}
