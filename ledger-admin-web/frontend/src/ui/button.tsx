// SPDX-License-Identifier: AGPL-3.0-or-later
import { Link } from "@inertiajs/react";
import type { ComponentProps, ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { cx } from "./cx";

export type Look = "primary" | "secondary" | "ghost" | "danger";

// the border that does not show keeps the edge of a filled button where a high contrast theme takes the background away
const LOOK: Record<Look, string> = {
  primary: "border border-transparent bg-solid text-on-solid hover:opacity-90",
  secondary: "border border-control bg-surface text-ink hover:bg-hover",
  ghost: "text-ink hover:bg-hover",
  danger: "border border-transparent bg-bad-soft text-bad hover:brightness-95",
};

interface Common {
  look?: Look;
  /** Only an icon: give the name of the button in `label`. */
  label?: string;
  icon?: ReactNode;
  children?: ReactNode;
  className?: string;
}

function useClasses({ look = "secondary", label, className }: Common): string {
  const { touch } = useKit();
  return cx(
    // words that are wider than what holds the button take more lines, as large text makes them
    "inline-flex max-w-full shrink-0 items-center justify-center gap-2 rounded-md text-center font-medium transition-colors",
    "disabled:pointer-events-none disabled:opacity-50 [&_svg]:size-4 [&_svg]:shrink-0",
    // a least height: words that take two lines make the button higher instead of standing over what is around it
    touch ? "min-h-11 py-1 text-base" : "min-h-8 text-sm",
    label ? (touch ? "w-11" : "w-8") : touch ? "px-4" : "px-3",
    LOOK[look],
    className,
  );
}

export function Button({
  look,
  label,
  icon,
  children,
  className,
  ...rest
}: Common & Omit<ComponentProps<"button">, "className" | "children">) {
  return (
    <button
      type="button"
      {...rest}
      data-danger={look === "danger" || undefined}
      aria-label={label ?? rest["aria-label"]}
      title={rest.title ?? label}
      className={useClasses({ look, label, className })}
    >
      {icon}
      {children}
    </button>
  );
}

/** A link that looks like a button. `plain` leaves the pages of the console (a download, another site). */
export function ButtonLink({
  look,
  label,
  icon,
  children,
  className,
  href,
  plain,
  keep,
  ...rest
}: Common & {
  href: string;
  plain?: boolean;
  /** Another part of the same page: what is not brought anew stays. */ keep?: boolean;
  download?: boolean;
  rel?: string;
  "aria-label"?: string;
}) {
  const classes = useClasses({ look, label, className });
  const inside = (
    <>
      {icon}
      {children}
    </>
  );
  return plain ? (
    <a
      rel="noopener noreferrer"
      {...rest}
      data-danger={look === "danger" || undefined}
      href={href}
      aria-label={label ?? rest["aria-label"]}
      title={label}
      className={classes}
    >
      {inside}
    </a>
  ) : (
    <Link
      rel={rest.rel}
      preserveState={keep}
      data-danger={look === "danger" || undefined}
      href={href}
      aria-label={label ?? rest["aria-label"]}
      title={label}
      className={classes}
    >
      {inside}
    </Link>
  );
}
