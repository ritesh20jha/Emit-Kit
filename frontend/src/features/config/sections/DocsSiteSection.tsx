import { Panel } from "@/features/projects";
import { FormField, Input } from "@/ui";

/** Where the docs site is served from. Shown only while the Docs site output is selected. */
export function DocsSiteSection() {
  return (
    <Panel title="Docs site">
      <FormField
        name="docsSiteBasePath"
        label="Docs base path"
        description="Path the docs site is served under on GitHub Pages, such as /my-api/. Leave blank for the root."
      >
        <Input className="font-mono" />
      </FormField>
    </Panel>
  );
}
