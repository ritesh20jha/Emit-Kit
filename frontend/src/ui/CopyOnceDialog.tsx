import { type RefObject, useId } from "react";
import { Button } from "./Button";
import { CopyButton } from "./CopyButton";
import { Dialog } from "./Dialog";
import { Input } from "./Input";
import { Label } from "./Label";

export interface CopyOnceDialogProps {
  open: boolean;
  /** The secret. The parent owns it; this component keeps no copy. */
  value: string;
  title: string;
  description: string;
  /** Only the "I've copied it" button calls this. Escape, outside clicks and the X are blocked. */
  onClose(): void;
  /** Takes focus back when the dialog closes. Use it when the opener unmounts. */
  returnFocusRef?: RefObject<HTMLElement | null>;
}

/** Shows a secret once. It cannot be dismissed except by "I've copied it", so the value is not lost by accident. */
export function CopyOnceDialog({ open, value, title, description, onClose, returnFocusRef }: CopyOnceDialogProps) {
  const fieldId = useId();
  const noteId = useId();
  return (
    <Dialog
      open={open}
      dismissible={false}
      title={title}
      description={description}
      returnFocusRef={returnFocusRef}
      footer={<Button onClick={onClose}>I've copied it</Button>}
    >
      <div className="flex flex-col gap-1.5">
        <Label htmlFor={fieldId}>Value</Label>
        <div className="flex items-center gap-2">
          <Input
            id={fieldId}
            readOnly
            value={value}
            className="font-mono"
            aria-describedby={noteId}
            onFocus={(event) => event.currentTarget.select()}
          />
          <CopyButton value={value} />
        </div>
        <p id={noteId} className="text-xs text-fg-muted">
          You won't be able to see it again.
        </p>
      </div>
    </Dialog>
  );
}
