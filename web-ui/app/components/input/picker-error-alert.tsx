import { Alert } from "~/components/ui/alert";

export function PickerErrorAlert({
  error,
  className,
}: {
  error: string | null;
  className?: string;
}) {
  if (!error) return null;
  return (
    <Alert variant="destructive" size="compact" className={className}>
      {error}
    </Alert>
  );
}
