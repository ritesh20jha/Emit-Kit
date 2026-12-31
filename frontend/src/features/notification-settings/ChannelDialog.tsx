import { zodResolver } from "@hookform/resolvers/zod";
import { type RefObject, useId, useRef } from "react";
import { Controller, FormProvider, useForm, useWatch } from "react-hook-form";
import { Button, Checkbox, Dialog, FieldError, FormField, Input, SecretField, Select, toast } from "@/ui";
import { type Channel, type ChannelPatchRequest, type ChannelRequest, useCreateChannel, useUpdateChannel } from "./api";
import {
  ADD_CHANNEL_VALUES,
  CHANNEL_KIND_LABEL,
  type ChannelFormValues,
  type ChannelKind,
  channelSchema,
  channelToValues,
  EMAIL_LABEL,
  toCreateRequest,
  toPatchRequest,
  WEBHOOK_HELP,
  WEBHOOK_LABEL,
  WEBHOOK_PLACEHOLDER,
} from "./schemas";

/** One save: the request for the mode the dialog is in. */
type SaveRequest = { create: ChannelRequest } | { update: ChannelPatchRequest };

const KIND_OPTIONS = (Object.keys(CHANNEL_KIND_LABEL) as ChannelKind[]).map((value) => ({
  value,
  label: CHANNEL_KIND_LABEL[value],
}));

export interface ChannelDialogProps {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  orgId: string;
  /** The channel to edit. Unset to add one. */
  channel?: Channel;
  /** Takes focus when the dialog closes (see DialogFrame). */
  returnFocusRef: RefObject<HTMLElement | null>;
}

/**
 * Adds a notification channel, or edits one. Not dismissible while a save runs, so its outcome is never lost to a
 * close. The form lives inside the dialog, so each open starts from fresh values.
 */
export function ChannelDialog({ open, onOpenChange, orgId, channel, returnFocusRef }: ChannelDialogProps) {
  const formId = useId();
  const create = useCreateChannel(orgId);
  const update = useUpdateChannel(orgId, channel?.id ?? "");
  const saving = channel ? update.isPending : create.isPending;
  // Set from the first submit until its request settles. isPending only updates on a later render, so two submits in
  // one tick would both get past it.
  const sending = useRef(false);

  /** Closing drops the mutation's state, which holds the request and so any webhook URL in it. */
  function close(next: boolean) {
    if (!next) {
      create.reset();
      update.reset();
    }
    onOpenChange(next);
  }

  function save(request: SaveRequest) {
    if (sending.current) return;
    sending.current = true;
    const settled = () => {
      sending.current = false;
    };
    // A failed save keeps the dialog and its input. Its mutation is reset so the URL does not stay in the cache.
    const failed = () => {
      settled();
      if ("update" in request) update.reset();
      else create.reset();
    };
    const done = () => {
      settled();
      toast.success("Channel saved");
      close(false);
    };
    if ("update" in request) update.mutate(request.update, { onSuccess: done, onError: failed });
    else create.mutate(request.create, { onSuccess: done, onError: failed });
  }

  return (
    <Dialog
      open={open}
      onOpenChange={close}
      // Not dismissible while a save runs, so the outcome is never lost to a close.
      dismissible={!saving}
      returnFocusRef={returnFocusRef}
      title={channel ? "Edit notification channel" : "Add notification channel"}
      description={
        channel
          ? "The kind cannot change."
          : "Email goes to up to 10 addresses. Slack and Discord post to a webhook."
      }
      footer={
        <>
          <Button variant="secondary" disabled={saving} onClick={() => close(false)}>
            Cancel
          </Button>
          <Button type="submit" form={formId} loading={saving}>
            {channel ? "Save" : "Add channel"}
          </Button>
        </>
      }
    >
      <ChannelForm formId={formId} channel={channel} onSave={save} onNoChange={() => close(false)} />
    </Dialog>
  );
}

interface ChannelFormProps {
  formId: string;
  channel?: Channel;
  onSave: (request: SaveRequest) => void;
  /** An edit with nothing changed closes without a request. */
  onNoChange: () => void;
}

function ChannelForm({ formId, channel, onSave, onNoChange }: ChannelFormProps) {
  const form = useForm<ChannelFormValues>({
    resolver: zodResolver(channelSchema(channel)),
    defaultValues: channel ? channelToValues(channel) : ADD_CHANNEL_VALUES,
  });
  const kind = useWatch({ control: form.control, name: "kind" });
  const helpId = useId();
  const errorId = useId();

  function submit(values: ChannelFormValues) {
    if (channel === undefined) {
      onSave({ create: toCreateRequest(values) });
      return;
    }
    const patch = toPatchRequest(values, channel);
    if (Object.keys(patch).length === 0) onNoChange();
    else onSave({ update: patch });
  }

  return (
    <FormProvider {...form}>
      <form id={formId} noValidate onSubmit={form.handleSubmit(submit)} className="flex flex-col gap-4">
        <FormField name="name" label="Name">
          <Input autoComplete="off" />
        </FormField>
        <FormField name="kind" label="Kind">
          <Select
            options={KIND_OPTIONS}
            disabled={channel !== undefined}
            // A target typed for one kind is not valid for another, and a webhook must not land in the email input.
            onValueChange={() => {
              form.setValue("target", "");
              form.clearErrors("target");
            }}
          />
        </FormField>
        {kind === "EMAIL" ? (
          <FormField name="target" label={EMAIL_LABEL} description="Up to 10 addresses, separated by commas.">
            <Input autoComplete="off" spellCheck={false} />
          </FormField>
        ) : (
          <Controller
            control={form.control}
            name="target"
            render={({ field, fieldState }) => {
              const invalid = fieldState.error !== undefined;
              const describedBy = [helpId, invalid ? errorId : undefined].filter(Boolean).join(" ");
              return (
                <div className="flex flex-col gap-1.5">
                  <SecretField
                    label={WEBHOOK_LABEL}
                    // Only an existing webhook has a stored URL to show as "Key set".
                    isSet={channel !== undefined}
                    placeholder={WEBHOOK_PLACEHOLDER[kind]}
                    ref={field.ref}
                    value={field.value}
                    onChange={(value) => {
                      field.onChange(value);
                      form.clearErrors("target");
                    }}
                    aria-invalid={invalid || undefined}
                    aria-describedby={describedBy}
                  />
                  <p id={helpId} className="text-xs text-fg-subtle">
                    {WEBHOOK_HELP}
                  </p>
                  {invalid && <FieldError id={errorId}>{fieldState.error?.message}</FieldError>}
                </div>
              );
            }}
          />
        )}
        <FormField name="enabled" label="Enabled">
          <Checkbox />
        </FormField>
      </form>
    </FormProvider>
  );
}
