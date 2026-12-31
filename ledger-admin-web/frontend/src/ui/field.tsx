// SPDX-License-Identifier: AGPL-3.0-or-later
import { ChevronDown } from "lucide-react";
import { type ComponentProps, createContext, type ReactNode, useContext, useId } from "react";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { cx } from "./cx";

const CONTROL =
  "w-full rounded-md border border-control bg-surface text-ink placeholder:text-muted aria-invalid:border-bad disabled:bg-sunken disabled:text-muted";

/** 16px on touch devices, or the browser of a phone zooms into the input. */
const useSize = () => (useKit().touch ? "h-11 px-3 text-md" : "h-8 px-2.5 text-sm");

interface Described {
  id: string;
  "aria-describedby"?: string;
  "aria-invalid"?: true;
}

export interface FieldProps {
  label: string;
  hint?: ReactNode;
  error?: string;
  optional?: boolean;
  className?: string;
  /** Only for a control that others look up by its id. */
  id?: string;
  /** Gets the id and the descriptions for its control. */
  children: (control: Described) => ReactNode;
}

/** A labelled control: its label above it, and what is wrong with it below it. */
export function Field({ label, hint, error, optional, className, id: given, children }: FieldProps) {
  const own = useId();
  const id = given ?? own;
  const described = [error && `${id}-error`, hint && `${id}-hint`].filter(Boolean).join(" ");
  return (
    <div className={cx("grid content-start gap-1.5", className)}>
      <label htmlFor={id} className="text-sm font-medium">
        {label}
        {optional && <span className="ml-1.5 font-normal text-muted">{t("ui.optional")}</span>}
      </label>
      {children({ id, "aria-describedby": described || undefined, "aria-invalid": error ? true : undefined })}
      {error && (
        <p id={`${id}-error`} className="text-sm text-bad">
          {error}
        </p>
      )}
      {hint && (
        <p id={`${id}-hint`} className="text-xs text-muted">
          {hint}
        </p>
      )}
    </div>
  );
}

export function Input({ className, ...rest }: ComponentProps<"input">) {
  return <input autoComplete="off" {...rest} className={cx(CONTROL, useSize(), className)} />;
}

export function Textarea({ className, ...rest }: ComponentProps<"textarea">) {
  const { touch } = useKit();
  return (
    <textarea rows={4} {...rest} className={cx(CONTROL, "block resize-y py-2", touch ? "px-3 text-md" : "px-2.5 text-sm", className)} />
  );
}

export interface Option {
  value: string;
  label: string;
  disabled?: boolean;
  /** In a choice of several values: it cannot be chosen together with others. */
  alone?: boolean;
}

/** The select of the browser: every device opens it in the way its people know. */
export function Select({ options, className, ...rest }: { options: Option[] } & Omit<ComponentProps<"select">, "children">) {
  return (
    <span className={cx("relative block", className)}>
      <select {...rest} className={cx(CONTROL, useSize(), "appearance-none truncate pr-8")}>
        {options.map((option) => (
          <option key={option.value} value={option.value} disabled={option.disabled}>
            {option.label}
          </option>
        ))}
      </select>
      <ChevronDown aria-hidden="true" className="pointer-events-none absolute top-1/2 right-2.5 size-4 -translate-y-1/2 text-muted" />
    </span>
  );
}

/** The id of what is wrong with the choices of the {@link FieldGroup} around them; nothing where nothing is. */
const GroupError = createContext<string | undefined>(undefined);

/** A choice with its own label; the whole line can be pressed. `error` is what is wrong with this one alone, told below it. */
export function Choice({
  label,
  hint,
  error,
  type = "checkbox",
  className,
  ...rest
}: { label: ReactNode; hint?: ReactNode; error?: string } & ComponentProps<"input">) {
  const { touch } = useKit();
  const id = useId();
  const group = useContext(GroupError);
  const wrong = error ? id : group;
  return (
    <>
      <label className={cx("flex items-start gap-2.5", touch ? "min-h-11 py-2.5" : "min-h-6 py-0.5", className)}>
        <input
          type={type}
          {...rest}
          aria-invalid={wrong ? true : undefined}
          aria-describedby={wrong}
          className="mt-0.75 size-4 shrink-0 accent-accent"
        />
        <span className="min-w-0">
          {label}
          {hint && <span className="block text-xs text-muted">{hint}</span>}
        </span>
      </label>
      {error && (
        <p id={id} className="text-sm text-bad">
          {error}
        </p>
      )}
    </>
  );
}

/** Fields that belong together, with their name. */
export const FieldGroup = ({
  legend,
  hint,
  error,
  children,
  className,
}: {
  legend: string;
  hint?: ReactNode;
  error?: string;
  children: ReactNode;
  className?: string;
}) => {
  const id = useId();
  return (
  // a fieldset is as wide as its widest content unless told otherwise; a long tag would push the dialog past the screen
  <fieldset aria-describedby={error && id} className={cx("grid min-w-0 gap-3", className)}>
    <legend className="mb-1.5 text-sm font-medium">{legend}</legend>
    {hint && <p className="text-xs text-muted">{hint}</p>}
    {/* above the choices: under a long list of them it would be out of sight */}
    {error && (
      <p id={id} className="text-sm text-bad">
        {error}
      </p>
    )}
    <GroupError value={error ? id : undefined}>{children}</GroupError>
  </fieldset>
  );
};
