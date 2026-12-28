import * as React from "react";
import { useTranslation } from "react-i18next";

import { extractErrorMessage } from "~/lib/error";
import { onWebAuthRequired, requestWebAuthToken } from "~/services/api";
import { Alert } from "~/components/ui/alert";
import { Button } from "~/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "~/components/ui/dialog";
import { Field, FieldControl, FieldLabel } from "~/components/ui/field";
import { Input } from "~/components/ui/input";

export function WebAuthGate() {
  const { t } = useTranslation();
  const [open, setOpen] = React.useState(false);
  const [password, setPassword] = React.useState("");
  const [submitting, setSubmitting] = React.useState(false);
  const [error, setError] = React.useState<string | null>(null);
  const inputRef = React.useRef<HTMLInputElement | null>(null);
  const errorRafRef = React.useRef<number | null>(null);
  const errorId = React.useId();
  const prevSubmittingRef = React.useRef(false);

  const clearPendingErrorRaf = React.useCallback(() => {
    if (errorRafRef.current !== null) {
      window.cancelAnimationFrame(errorRafRef.current);
      errorRafRef.current = null;
    }
  }, []);

  React.useEffect(() => clearPendingErrorRaf, [clearPendingErrorRaf]);

  React.useEffect(() => {
    return onWebAuthRequired(() => {
      clearPendingErrorRaf();
      setOpen(true);
      setSubmitting(false);
      setError(null);
      setPassword("");
    });
  }, [clearPendingErrorRaf]);

  React.useEffect(() => {
    if (open && prevSubmittingRef.current && !submitting) {
      inputRef.current?.focus();
    }
    prevSubmittingRef.current = submitting;
  }, [open, submitting]);

  const onSubmit = React.useCallback(
    async (event: React.FormEvent<HTMLFormElement>) => {
      event.preventDefault();
      clearPendingErrorRaf();
      if (password.length === 0) {
        const requiredMessage = t("web_auth_gate.password_required");
        if (error === requiredMessage) {
          setError(null);
          errorRafRef.current = window.requestAnimationFrame(() => {
            errorRafRef.current = null;
            setError(requiredMessage);
          });
        } else {
          setError(requiredMessage);
        }
        return;
      }

      setSubmitting(true);
      setError(null);
      try {
        await requestWebAuthToken(password);
        setOpen(false);
        window.location.reload();
      } catch (submitError) {
        setError(extractErrorMessage(submitError, t("web_auth_gate.unlock_failed")));
      } finally {
        setSubmitting(false);
      }
    },
    [clearPendingErrorRaf, error, password, t],
  );

  return (
    <Dialog open={open}>
      <DialogContent
        aria-modal="true"
        showCloseButton={false}
        className="sm:max-w-sm"
        onEscapeKeyDown={(event) => event.preventDefault()}
        onInteractOutside={(event) => event.preventDefault()}
        onOpenAutoFocus={(event) => {
          event.preventDefault();
          inputRef.current?.focus();
        }}
      >
        <DialogHeader>
          <DialogTitle>{t("web_auth_gate.title")}</DialogTitle>
          <DialogDescription>{t("web_auth_gate.description")}</DialogDescription>
        </DialogHeader>
        <form className="space-y-3" onSubmit={onSubmit}>
          <Field>
            <FieldLabel className="sr-only">{t("web_auth_gate.password_placeholder")}</FieldLabel>
            <FieldControl aria-describedby={error ? errorId : undefined}>
              <Input
                ref={inputRef}
                type="password"
                value={password}
                onChange={(event) => setPassword(event.target.value)}
                placeholder={t("web_auth_gate.password_placeholder")}
                autoComplete="current-password"
                disabled={submitting}
                aria-invalid={Boolean(error)}
              />
            </FieldControl>
          </Field>
          {error ? (
            <Alert
              id={errorId}
              variant="destructive"
              size="compact"
              className="border-0 bg-transparent p-0 text-sm text-destructive"
            >
              {error}
            </Alert>
          ) : null}
          <Button className="w-full" type="submit" disabled={submitting}>
            {submitting ? t("web_auth_gate.unlocking") : t("web_auth_gate.unlock")}
          </Button>
        </form>
      </DialogContent>
    </Dialog>
  );
}
