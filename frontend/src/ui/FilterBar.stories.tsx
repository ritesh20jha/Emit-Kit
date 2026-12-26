import type { Meta, StoryObj } from "@storybook/react-vite";
import { useState } from "react";
import { FilterBar, type FilterBarProps, type FilterField } from "./FilterBar";

const FIELDS: FilterField[] = [
  { key: "actor", label: "Actor", kind: "text" },
  {
    key: "action",
    label: "Action",
    kind: "select",
    placeholder: "All actions",
    options: [
      { value: "all", label: "All actions" },
      { value: "run.trigger", label: "run.trigger" },
      { value: "project.create", label: "project.create" },
    ],
  },
  { key: "targetType", label: "Target type", kind: "text" },
  { key: "from", label: "From", kind: "date" },
  { key: "to", label: "To", kind: "date" },
];

const meta = {
  title: "UI/FilterBar",
  component: FilterBar,
  args: { fields: FIELDS, values: {}, onChange: () => {} },
} satisfies Meta<typeof FilterBar>;

export default meta;
type Story = StoryObj<typeof meta>;

/** A bar that keeps the values it sends, so the story can be used by hand. */
function ControlledFilterBar({ initial, ...args }: Omit<FilterBarProps, "values" | "onChange"> & { initial: Record<string, string> }) {
  const [values, setValues] = useState(initial);
  return <FilterBar {...args} values={values} onChange={setValues} />;
}

export const Empty: Story = {
  render: (args) => <ControlledFilterBar {...args} initial={{}} />,
};

export const Filled: Story = {
  render: (args) => (
    <ControlledFilterBar {...args} initial={{ actor: "u1", action: "run.trigger", from: "2026-11-01", to: "2026-11-30" }} />
  ),
};

export const WithClear: Story = {
  render: (args) => <ControlledFilterBar {...args} initial={{ targetType: "run" }} />,
};
