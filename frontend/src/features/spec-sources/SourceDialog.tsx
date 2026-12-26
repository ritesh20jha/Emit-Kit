import { zodResolver } from "@hookform/resolvers/zod";
import { type RefObject, useId, useState } from "react";
import { Controller, FormProvider, useForm, useWatch } from "react-hook-form";
import { AppError, failureFeedback } from "@/lib/api/appError";
import type { components } from "@/lib/api/generated/schema";
import { Button, Dialog, FieldError, FormField, Input, SecretField, Select, toast } from "@/ui";
import type { SpecSource } from "./api";
import {
  type CreateSpecSourceRequest,
  type UpdateSpecSourceRequest,
  useCreateSpecSource,
  useUpdateSpecSource,
} from "./sources-api";
import {
  createSourceSchema,
  EMPTY_SOURCE_VALUES,
  editSourceSchema,
  SOURCE_FIELDS,
  type SourceFormValues,
  sourceToValues,
  toCreateRequest,
  toUpdateRequest,
} from "./sources-schemas";

type SpecSourceKind = components["schemas"]["SpecSourceKind"];

/** One save: the request for the mode the dialog is in. */
type SaveRequest = { create: CreateSpecSourceRequest } | { update: UpdateSpecSourceRequest };

interface SaveHandlers {
  onSuccess: () => void;
  onError: (error: unknown) => void;
}

const KIND_LABELS: Record<SpecSourceKind, string> = { REPO_FILE: "Repository file", URL: "URL" };

export interface SourceDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  projectId: string;
  /** The source to edit. Unset to add one. */
  source?: SpecSource;
  /** Whether the URL kind is offered (SPEC_URL). */
  urlEnabled: boolean;
  /** Takes focus when the dialog closes (see DialogFrame). */
  returnFocusRef: RefObject<HTMLElement | null>;
}

/**
 * Adds a spec source, or edits one. The mutations live here, so the footer's submit button can show the saving
 * state. The form lives inside the dialog, so each open starts from fresh values.
 */
export function SourceDialog({ open, onOpenChange, projectId, source, urlEnabled, returnFocusRef }: SourceDialogProps) {
  const formId = useId();
  const create = useCreateSpecSource(projectId);
  const update = useUpdateSpecSource(source?.id ?? "", projectId);
  const saving = source ? update.isPending : create.isPending;

  /** Closing drops the mutation's state, which holds the request (and any header in it). */
  function close(next: boolean) {
    if (!next) {
      create.reset();
      update.reset();
    }
    onOpenChange(next);
  }

  function save(request: SaveRequest, handlers: SaveHandlers) {
    if (saving) return;
    if ("update" in request) update.mutate(request.update, handlers);
    else create.mutate(request.create, handlers);
  }

  return (
    <Dialog
      open={open}
      onOpenChange={close}
      // Not dismissible while a save runs, so the outcome is never lost to a close.
      dismissible={!saving}
      returnFocusRef={returnFocusRef}
      title={source ? "Edit spec source" : "Add spec source"}
      description={
        source ? "The slug and kind are set when a source is added." : "Each source is an OpenAPI spec that the project generates from."
      }
      footer={
        <>
          <Button variant="secondary" disabled={saving} onClick={() => close(false)}>
            Cancel
          </Button>
          <Button type="submit" form={formId} loading={saving}>
            {source ? "Save" : "Add source"}
          </Button>
        </>
      }
    >
      <SourceForm formId={formId} source={source} urlEnabled={urlEnabled} onSave={save} onDone={() => close(false)} />
    </Dialog>
  );
}

function isSourceField(name: string): name is keyof SourceFormValues {
  return (SOURCE_FIELDS as string[]).includes(name);
}

interface SourceFormProps {
  formId: string;
  source?: SpecSource;
  urlEnabled: boolean;
  onSave: (request: SaveRequest, handlers: SaveHandlers) => void;
  onDone: () => void;
}

function SourceForm({ formId, source, urlEnabled, onSave, onDone }: SourceFormProps) {
  const locked = source !== undefined;
  const form = useForm<SourceFormValues>({
    resolver: zodResolver(source ? editSourceSchema : createSourceSchema),
    defaultValues: source ? sourceToValues(source) : EMPTY_SOURCE_VALUES,
  });
  const kind = useWatch({ control: form.control, name: "kind" });
  const [alert, setAlert] = useState<{ message: string; code?: string } | null>(null);
  const headerHelpId = useId();
  const headerErrorId = useId();
  const kindOptions = (["REPO_FILE", "URL"] as const)
    .filter((value) => value === "REPO_FILE" || urlEnabled || value === source?.kind)
    .map((value) => ({ value, label: KIND_LABELS[value] }));

  function submit(values: SourceFormValues) {
    setAlert(null);
    const request: SaveRequest = source ? { update: toUpdateRequest(values, source) } : { create: toCreateRequest(values) };
    onSave(request, {
      onSuccess: () => {
        toast.success(source ? "Spec source saved" : "Spec source added");
        onDone();
      },
      onError: showError,
    });
  }

  /**
   * Puts each server error that names a form field on that field. A 409 on create is the slug already taken. Any
   * other failure, such as a detail-only 400, shows in the alert and keeps the input.
   */
  function showError(error: unknown) {
    const fieldErrors = error instanceof AppError ? (error.fieldErrors ?? {}) : {};
    let first: keyof SourceFormValues | null = null;
    for (const [field, message] of Object.entries(fieldErrors)) {
      if (!isSourceField(field)) continue;
      form.setError(field, { type: "server", message });
      first ??= field;
    }
    if (!source && error instanceof AppError && error.status === 409) {
      form.setError("slug", { type: "server", message: failureFeedback(error).message });
      first ??= "slug";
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
        <FormField name="name" label="Name">
          <Input autoComplete="off" />
        </FormField>
        <FormField name="slug" label="Slug">
          <Input className="font-mono" autoComplete="off" spellCheck={false} disabled={locked} />
        </FormField>
        <FormField name="kind" label="Kind">
          <Select
            options={kindOptions}
            disabled={locked}
            onValueChange={() => form.clearErrors(["specPath", "url", "urlAuthHeader"])}
          />
        </FormField>
        {kind === "URL" ? (
          <>
            <FormField name="url" label="Spec URL">
              <Input className="font-mono" placeholder="https://example.com/openapi.yaml" autoComplete="off" spellCheck={false} />
            </FormField>
            <Controller
              control={form.control}
              name="urlAuthHeader"
              render={({ field, fieldState }) => {
                const invalid = fieldState.error !== undefined;
                const describedBy = [headerHelpId, invalid ? headerErrorId : undefined].filter(Boolean).join(" ");
                return (
                  <div className="flex flex-col gap-1.5">
                    <SecretField
                      label="Auth header"
                      isSet={source?.urlAuthHeaderSet ?? false}
                      placeholder="Authorization: Bearer <token>"
                      ref={field.ref}
                      value={field.value}
                      onChange={(value) => {
                        field.onChange(value);
                        form.clearErrors("urlAuthHeader");
                      }}
                      aria-invalid={invalid || undefined}
                      aria-describedby={describedBy}
                    />
                    <p id={headerHelpId} className="text-xs text-fg-subtle">
                      Sent with each fetch as one line, Name: value.
                    </p>
                    {invalid && <FieldError id={headerErrorId}>{fieldState.error?.message}</FieldError>}
                  </div>
                );
              }}
            />
          </>
        ) : (
          <FormField name="specPath" label="Spec file path" description="Relative to the repository root. .yaml, .yml or .json.">
            <Input className="font-mono" placeholder="openapi/billing.yaml" autoComplete="off" spellCheck={false} />
          </FormField>
        )}
        <FormField name="packageSuffix" label="Package suffix" description="Optional. Lowercase letters, digits and hyphens, up to 30.">
          <Input className="font-mono" autoComplete="off" spellCheck={false} />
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
