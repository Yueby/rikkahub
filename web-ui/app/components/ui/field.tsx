import * as React from "react"
import { Slot } from "radix-ui"

import { Label } from "~/components/ui/label"
import { cn } from "~/lib/utils"

interface FieldContextValue {
  id: string
  descriptionId: string
  hasDescription: boolean
  registerDescription: () => () => void
}

const FieldContext = React.createContext<FieldContextValue | null>(null)

function useField() {
  const context = React.useContext(FieldContext)
  if (!context) {
    throw new Error("useField must be used within a <Field> component.")
  }
  return context
}

interface FieldProps extends React.ComponentProps<"div"> {
  id?: string
}

function Field({ id: providedId, className, ...props }: FieldProps) {
  const generatedId = React.useId()
  const id = providedId ?? generatedId
  const descriptionId = `${id}-description`
  const [descriptionCount, setDescriptionCount] = React.useState(0)

  const registerDescription = React.useCallback(() => {
    setDescriptionCount((count) => count + 1)
    return () => {
      setDescriptionCount((count) => Math.max(0, count - 1))
    }
  }, [])

  const contextValue = React.useMemo<FieldContextValue>(
    () => ({
      id,
      descriptionId,
      hasDescription: descriptionCount > 0,
      registerDescription,
    }),
    [descriptionCount, descriptionId, id, registerDescription]
  )

  return (
    <FieldContext.Provider value={contextValue}>
      <div data-slot="field" className={className} {...props} />
    </FieldContext.Provider>
  )
}

function FieldLabel({
  className,
  htmlFor,
  ...props
}: React.ComponentProps<typeof Label>) {
  const { id } = useField()

  return (
    <Label
      data-slot="field-label"
      htmlFor={htmlFor ?? id}
      className={className}
      {...props}
    />
  )
}

function FieldDescription({
  className,
  id: providedId,
  ...props
}: React.ComponentProps<"p">) {
  const { descriptionId, registerDescription } = useField()

  React.useLayoutEffect(() => registerDescription(), [registerDescription])

  return (
    <p
      data-slot="field-description"
      id={providedId ?? descriptionId}
      className={cn("text-muted-foreground text-xs", className)}
      {...props}
    />
  )
}

function FieldControl({
  id: providedId,
  "aria-describedby": ariaDescribedBy,
  ...props
}: React.ComponentProps<typeof Slot.Root>) {
  const { id, descriptionId, hasDescription } = useField()
  const describedBy = [hasDescription ? descriptionId : null, ariaDescribedBy]
    .filter(Boolean)
    .join(" ")

  return (
    <Slot.Root
      id={providedId ?? id}
      aria-describedby={describedBy || undefined}
      {...props}
    />
  )
}

export { Field, FieldControl, FieldDescription, FieldLabel, useField }
