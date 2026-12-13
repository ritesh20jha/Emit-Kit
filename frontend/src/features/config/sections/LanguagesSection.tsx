import { Controller, useFormContext } from "react-hook-form";
import { Panel } from "@/features/projects";
import type { FeatureFlag } from "@/lib/features";
import { CheckGroup } from "../CheckGroup";
import { type ConfigValues, choices, LANGUAGE_FLAGS, LANGUAGE_LABELS, SDK_LANGUAGES } from "../schema";

/** The languages the SDK is generated for. A flagged language is listed only while its flag is on or it is selected. */
export function LanguagesSection({ flags }: { flags: ReadonlySet<FeatureFlag> }) {
  const { control } = useFormContext<ConfigValues>();
  return (
    <Panel title="SDK languages">
      <Controller
        control={control}
        name="sdkLanguages"
        // A language change can clear the React Query error, which sits on outputs.
        rules={{ deps: ["outputs"] }}
        render={({ field, fieldState }) => (
          <CheckGroup
            legend="SDK languages"
            choices={choices(
              SDK_LANGUAGES.filter((language) => {
                const flag = LANGUAGE_FLAGS[language];
                return flag === undefined || flags.has(flag) || field.value.includes(language);
              }),
              LANGUAGE_LABELS,
            )}
            value={field.value}
            onChange={field.onChange}
            error={fieldState.error?.message}
          />
        )}
      />
    </Panel>
  );
}
