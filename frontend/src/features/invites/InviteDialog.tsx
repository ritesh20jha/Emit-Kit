import { zodResolver } from "@hookform/resolvers/zod";
import type { UseMutationResult } from "@tanstack/react-query";
import { type RefObject, useId, useState } from "react";
import { FormProvider, useForm } from "react-hook-form";
import { z } from "zod";
import { RoleSelect } from "@/features/members";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { Button, Dialog, FormField, Input, toast } from "@/ui";
import { type CreateInviteRequest, type Invite, useCreateInvite } from "./api";

const inviteSchema = z.object({
  email: z
    .string()
    .min(1, "Enter an email address.")
    .max(255, "Use at most 255 characters.")
    .email("Enter a valid email address."),
  role: z.enum(["ADMIN", "EDITOR", "VIEWER"]),
});

type InviteFormValues = z.infer<typeof inviteSchema>;
type CreateMutation = UseMutationResult<Invite, Error, CreateInviteRequest>;

export interface InviteDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  orgId: string;
  /** Takes focus when the dialog closes (see DialogFrame). */
  returnFocusRef: RefObject<HTMLElement | null>;
}

/**
 * Invites one person by email with a role. Not dismissible while the request runs, so its outcome is never lost to a
 * close. The form lives inside the dialog, so each open starts from empty values.
 */
export function InviteDialog({ open, onOpenChange, orgId, returnFocusRef }: InviteDialogProps) {
  const formId = useId();
  const create = useCreateInvite(orgId);

  return (
    <Dialog
      open={open}
      onOpenChange={onOpenChange}
      dismissible={!create.isPending}
      returnFocusRef={returnFocusRef}
      title="Invite a member"
      description="They join with the role you choose once they accept."
      footer={
        <>
          <Button variant="secondary" disabled={create.isPending} onClick={() => onOpenChange(false)}>
            Cancel
          </Button>
          <Button type="submit" form={formId} loading={create.isPending}>
            Send invite
          </Button>
        </>
      }
    >
      <InviteForm formId={formId} create={create} onSent={() => onOpenChange(false)} />
    </Dialog>
  );
}

interface InviteFormProps {
  formId: string;
  create: CreateMutation;
  onSent: () => void;
}

function InviteForm({ formId, create, onSent }: InviteFormProps) {
  const form = useForm<InviteFormValues>({
    resolver: zodResolver(inviteSchema),
    defaultValues: { email: "", role: "VIEWER" },
  });
  const [alert, setAlert] = useState<{ message: string; code?: string } | null>(null);

  function submit(values: InviteFormValues) {
    setAlert(null);
    create.mutate(values, {
      onSuccess: () => {
        toast.success(`Invite sent to ${values.email}`);
        onSent();
      },
      onError: showError,
    });
  }

  /**
   * A 409 means a pending invite already exists for this email, so its message goes on the email field. Other field
   * errors go on their fields too. Any other failure shows in the alert and keeps the input.
   */
  function showError(error: unknown) {
    const fieldErrors = error instanceof AppError ? (error.fieldErrors ?? {}) : {};
    let first: keyof InviteFormValues | null = null;
    for (const field of ["email", "role"] as const) {
      const message = fieldErrors[field];
      if (message) {
        form.setError(field, { type: "server", message });
        first ??= field;
      }
    }
    if (error instanceof AppError && error.status === 409) {
      form.setError("email", { type: "server", message: failureFeedback(error).message });
      first ??= "email";
    }
    if (first) {
      form.setFocus(first);
      return;
    }
    setAlert(failureFeedback(error));
  }

  return (
    <FormProvider {...form}>
      <form id={formId} noValidate onSubmit={form.handleSubmit(submit)} className="flex flex-col gap-4">
        <FormField name="email" label="Email">
          <Input type="email" autoComplete="off" spellCheck={false} />
        </FormField>
        <FormField name="role" label="Role">
          <RoleSelect />
        </FormField>
        {alert && (
          <div role="alert" className="flex flex-col gap-0.5 text-sm">
            <p className="text-status-failed">{alert.message}</p>
            {alert.code && <code className="font-mono text-xs text-fg-muted">{alert.code}</code>}
          </div>
        )}
      </form>
    </FormProvider>
  );
}
