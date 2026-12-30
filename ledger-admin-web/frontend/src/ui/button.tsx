// SPDX-License-Identifier: AGPL-3.0-or-later
import { Link } from "@inertiajs/react";
import type { ComponentProps, ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { cx } from "./cx";

export type Look = "primary" | "secondary" | "ghost" | "danger";

const LOOK: Record<Look, string> = {
  primary: "bg-solid text-on-solid hover:opacity-90",
  secondary: "border border-control bg-surface text-ink hover:bg-hover",
  ghost: "text-ink hover:bg-hover",
  danger: "bg-bad-soft text-bad hover:brightness-95",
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
    "inline-flex shrink-0 items-center justify-center gap-2 rounded-md font-medium whitespace-nowrap transition-colors",
    "disabled:pointer-events-none disabled:opacity-50 [&_svg]:size-4 [&_svg]:shrink-0",
    touch ? "h-11 text-base" : "h-8 text-sm",
    label ? (touch ? "w-11" : "w-8") : touch ? "px-4" : "px-3",
    LOOK[look],
    className,
  );
}

export function Button({ look, label, icon, children, className, ...rest }: Common & Omit<ComponentProps<"button">, "className" | "children">) {
  return (
    <button type="button" {...rest} data-danger={look === "danger" || undefined} aria-label={label ?? rest["aria-label"]} title={rest.title ?? label} className={useClasses({ look, label, className })}>
      {icon}
      {children}
    </button>
  );
}

/** A link that looks like a button. `plain` leaves the pages of the console (a download, another site). */
export function ButtonLink({ look, label, icon, children, className, href, plain, keep, ...rest }: Common & { href: string; plain?: boolean; /** Another part of the same page: what is not brought anew stays. */ keep?: boolean; download?: boolean; rel?: string; "aria-label"?: string }) {
  const classes = useClasses({ look, label, className });
  const inside = (
    <>
      {icon}
      {children}
    </>
  );
  return plain ? (
    <a rel="noopener noreferrer" {...rest} data-danger={look === "danger" || undefined} href={href} aria-label={label ?? rest["aria-label"]} title={label} className={classes}>
      {inside}
    </a>
  ) : (
    <Link rel={rest.rel} preserveState={keep} data-danger={look === "danger" || undefined} href={href} aria-label={label ?? rest["aria-label"]} title={label} className={classes}>
      {inside}
    </Link>
  );
}
