import type { Meta, StoryObj } from "@storybook/react-vite";
import { CopyOnceDialog } from "./CopyOnceDialog";

const meta = {
  title: "UI/CopyOnceDialog",
  component: CopyOnceDialog,
  // Open by default, so the baseline shows the dialog itself.
  args: {
    open: true,
    value: "emk_example_123",
    title: "New API token",
    description: "Copy it now. It is shown only once.",
    onClose: () => undefined,
  },
} satisfies Meta<typeof CopyOnceDialog>;

export default meta;
type Story = StoryObj<typeof meta>;

export const Default: Story = {};
