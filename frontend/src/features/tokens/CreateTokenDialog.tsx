import { zodResolver } from "@hookform/resolvers/zod";
import { type RefObject, useId, useRef, useState } from "react";
import { Controller, FormProvider, useForm } from "react-hook-form";
import { z } from "zod";
import { AppError, failureFeedback } from "@/lib/api/appError";
import { Button, Checkbox, Dialog, FieldError, FormField, Input, Label } from "@/ui";
import { type CreateTokenRequest, useCreateToken } from "./api";
import { TOKEN_SCOPES, type TokenScope } from "./scopes";

const INVALID_DATE = "Enter a valid date.";
const SCOPE_VALUES = TOKEN_SCOPES.map((scope) => scope.value) as [TokenScope, ...TokenScope[]];

/** The end of a YYYY-MM-DD day in the local time zone, or null when the text is not a real date. */
function endOfLocalDay(day: string): Date | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day);
  if (match === null) return null;
  const [year, month, date] = [Number(match[1]), Number(match[2]), Number(match[3])];
  const end = new Date(year, month - 1, date, 23, 59, 59, 999);
  // Date rolls an impossible day such as 2026-02-30 over into the next month, so the parts must still match.
  if (end.getFullYear() !== year || end.getMonth() !== month - 1 || end.getDate() !== date) return null;
  return end;
}

const tokenSchema = z.object({
  name: z.string().trim().min(1, "Enter a name.").max(80, "Use at most 80 characters."),
  scopes: z.array(z.enum(SCOPE_VALUES)).min(1, "Choose at least one scope."),
  /** A date the token works through. Empty means no expiry. */
  expiresOn: z.string().superRefine((value, ctx) => {
    if (value === "") return;
    const end = endOfLocalDay(value);
    if (end === null) ctx.addIssue({ code: "custom", message: INVALID_DATE });
    else if (end.getTime() < Date.now()) ctx.addIssue({ code: "custom", message: "Pick today or a later date." });
  }),
});

type TokenFormValues = z.infer<typeof tokenSchema>;
type TokenField = keyof TokenFormValues;

/** The form's fields in the order they appear on screen. A server error focuses the first of these that failed. */
const FORM_ORDER: TokenField[] = ["name", "scopes", "expiresOn"];

/** The form field each server field name is shown on. A field the form does not have is not shown inline. */
const SERVER_FIELDS = new Map<string, TokenField>([
  ["name", "name"],
  ["scopes", "scopes"],
  ["expiresAt", "expiresOn"],
]);

export interface CreateTokenDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  orgId: string;
  /** Takes focus back when the dialog is cancelled. The opener stays mounted, so focus goes back to it. */
  returnFocusRef: RefObject<HTMLElement | null>;
  /** Receives the plaintext once, when the server creates the token. The parent shows it and keeps it. */
  onCreated: (token: string) => void;
}

/**
 * Creates an API token. Success hands the plaintext to the parent and closes this dialog. Focus is left to the parent,
 * which opens the copy dialog. The mutation is reset on success, so the plaintext is not kept in the mutation cache.
 */
export function CreateTokenDialog({ open, onOpenChange, orgId, returnFocusRef, onCreated }: CreateTokenDialogProps) {
  const formId = useId();
  const create = useCreateToken(orgId);
  // Set just before a success close, so the close does not move focus away from the copy dialog.
  const handedOff = useRef(false);
  // Set while a request is in flight. A second submit before the first settles must not send again.
  const sending = useRef(false);

  function close(next: boolean) {
    if (!next) create.reset();
    onOpenChange(next);
  }

  function save(body: CreateTokenRequest, onError: (error: unknown) => void) {
    if (sending.current) return;
    sending.current = true;
    create.mutate(body, {
      onSuccess: (response) => {
        sending.current = false;
        handedOff.current = true;
        onCreated(response.token);
        create.reset();
        onOpenChange(false);
      },
      onError: (error) => {
        sending.current = false;
        onError(error);
      },
    });
  }

  return (
    <Dialog
      open={open}
      onOpenChange={close}
      // Not dismissible while the request runs, so the outcome is never lost to a close.
      dismissible={!create.isPending}
      returnFocusRef={returnFocusRef}
      onCloseAutoFocus={(event) => {
        if (!handedOff.current) return;
        handedOff.current = false;
        event.preventDefault();
      }}
      title="Create API token"
      description="Scripts and CI use the token to call the API for this organization."
      footer={
        <>
          <Button variant="secondary" disabled={create.isPending} onClick={() => close(false)}>
            Cancel
          </Button>
          <Button type="submit" form={formId} loading={create.isPending}>
            Create token
          </Button>
        </>
      }
    >
      <CreateTokenForm formId={formId} onSave={save} />
    </Dialog>
  );
}

interface CreateTokenFormProps {
  formId: string;
  onSave: (body: CreateTokenRequest, onError: (error: unknown) => void) => void;
}

/** The form inside the dialog. It mounts on each open, so every open starts from empty values. */
function CreateTokenForm({ formId, onSave }: CreateTokenFormProps) {
  const form = useForm<TokenFormValues>({
    resolver: zodResolver(tokenSchema),
    defaultValues: { name: "", scopes: [], expiresOn: "" },
  });
  const [alert, setAlert] = useState<{ message: string; code?: string } | null>(null);
  const expiryRef = useRef<HTMLInputElement>(null);
  const scopeErrorId = useId();

  /**
   * A browser leaves a date input empty when the text is not a real date, and flags it as bad input. The form value
   * then reads as "no expiry", so the flag is checked here as well. Focus moves to the date only when nothing else
   * failed; otherwise the form's own focus rule picks the first field.
   */
  function flagBadExpiry(focus: boolean): boolean {
    if (expiryRef.current?.validity.badInput !== true) return false;
    form.setError("expiresOn", { type: "manual", message: INVALID_DATE }, { shouldFocus: focus });
    return true;
  }

  function submit(values: TokenFormValues) {
    setAlert(null);
    // Client validation has passed, so the date is the only thing left to check.
    if (flagBadExpiry(true)) return;
    const expiry = values.expiresOn === "" ? null : endOfLocalDay(values.expiresOn);
    const body: CreateTokenRequest = {
      name: values.name,
      // The form's order, whatever order the boxes were ticked in.
      scopes: TOKEN_SCOPES.filter((scope) => values.scopes.includes(scope.value)).map((scope) => scope.value),
      ...(expiry ? { expiresAt: expiry.toISOString() } : {}),
    };
    onSave(body, showError);
  }

  /**
   * Client validation failed on some field. The old server message no longer applies. The date is still checked, but
   * it does not take focus: the form focuses the first field that failed.
   */
  function onInvalid() {
    setAlert(null);
    flagBadExpiry(false);
  }

  /**
   * Puts each server error that names a form field on that field, and focuses the first one in form order, whatever
   * order the server listed them in. Any other failure, such as a detail-only 400, shows in the alert and keeps the input.
   */
  function showError(error: unknown) {
    const fieldErrors = error instanceof AppError ? (error.fieldErrors ?? {}) : {};
    const failed = new Set<TokenField>();
    for (const [key, message] of Object.entries(fieldErrors)) {
      // scopes[0] names the scopes field, so the index is dropped.
      const field = SERVER_FIELDS.get(key.split(/[.[]/)[0] ?? "");
      if (field === undefined) continue;
      form.setError(field, { type: "server", message });
      failed.add(field);
    }
    const first = FORM_ORDER.find((field) => failed.has(field));
    if (first) {
      form.setFocus(first);
      return;
    }
    setAlert(failureFeedback(error));
  }

  return (
    <FormProvider {...form}>
      <form
        id={formId}
        noValidate
        onSubmit={(event) => {
          void form.handleSubmit(submit, onInvalid)(event);
        }}
        className="flex flex-col gap-4"
      >
        <FormField name="name" label="Name">
          <Input autoComplete="off" />
        </FormField>
        <Controller
          control={form.control}
          name="scopes"
          render={({ field, fieldState }) => {
            const invalid = fieldState.error !== undefined;
            return (
              <fieldset aria-describedby={invalid ? scopeErrorId : undefined} className="flex flex-col gap-3">
                <legend className="text-sm font-medium text-fg">Scopes</legend>
                {TOKEN_SCOPES.map((scope, index) => (
                  <ScopeCheckbox
                    key={scope.value}
                    label={scope.label}
                    help={scope.help}
                    checked={field.value.includes(scope.value)}
                    invalid={invalid}
                    errorId={scopeErrorId}
                    // The first box takes focus when a server error names the scopes.
                    fieldRef={index === 0 ? field.ref : undefined}
                    onChange={(checked) =>
                      field.onChange(
                        checked ? [...field.value, scope.value] : field.value.filter((value) => value !== scope.value),
                      )
                    }
                  />
                ))}
                {invalid && <FieldError id={scopeErrorId}>{fieldState.error?.message}</FieldError>}
              </fieldset>
            );
          }}
        />
        <FormField name="expiresOn" label="Expires on" description="Optional. The token works through the end of this day.">
          <Input ref={expiryRef} type="date" />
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

interface ScopeCheckboxProps {
  label: string;
  help: string;
  checked: boolean;
  /** The scopes field has an error. Each box is marked, and points at the error as well as its help text. */
  invalid: boolean;
  errorId: string;
  fieldRef?: (instance: HTMLButtonElement | null) => void;
  onChange: (checked: boolean) => void;
}

function ScopeCheckbox({ label, help, checked, invalid, errorId, fieldRef, onChange }: ScopeCheckboxProps) {
  const id = useId();
  const helpId = useId();
  return (
    <div className="flex items-start gap-2">
      <Checkbox
        id={id}
        ref={fieldRef}
        checked={checked}
        onCheckedChange={(next) => onChange(next === true)}
        aria-invalid={invalid}
        aria-describedby={invalid ? `${helpId} ${errorId}` : helpId}
        className="mt-0.5"
      />
      <div className="flex min-w-0 flex-col gap-0.5">
        <Label htmlFor={id}>{label}</Label>
        <p id={helpId} className="text-xs text-fg-subtle">
          {help}
        </p>
      </div>
    </div>
  );
}
