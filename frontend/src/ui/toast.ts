import { createElement } from "react";
import { toast as sonner } from "sonner";

/**
 * An API failure as the UI shows it: a plain-language message and the stable error code. Structural on
 * purpose, so AppError from the API layer satisfies it without ui/ importing lib/.
 */
export interface FeedbackError {
  message: string;
  code?: string;
}

/** A button on a toast, such as "View run" or "Retry run". */
export interface ToastAction {
  label: string;
  onClick: () => void;
}

export const toast = {
  success(message: string, action?: ToastAction) {
    return sonner.success(message, { action });
  },
  /** The message is the title; the code, when there is one, sits under it in mono so support can quote it. */
  error(error: FeedbackError, action?: ToastAction) {
    // Longer than the 4 s default, so the code can be read and copied.
    return sonner.error(error.message, {
      duration: 8000,
      description: error.code
        ? createElement("code", { className: "font-mono text-xs" }, error.code)
        : undefined,
      action,
    });
  },
  /** A neutral note, for an outcome that is neither a success nor a failure. */
  info(message: string) {
    return sonner.info(message);
  },
  dismiss(id?: string | number) {
    return sonner.dismiss(id);
  },
};
