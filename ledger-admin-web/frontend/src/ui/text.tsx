// SPDX-License-Identifier: AGPL-3.0-or-later
import { Check, Copy } from "lucide-react";
import { Fragment, type ReactNode, useEffect, useRef, useState } from "react";
import { useKit } from "@/devices/kit";
import { fullTime, shortTime } from "@/lib/format";
import { t } from "@/lib/i18n";
import { isHttp } from "@/lib/links";
import { Button } from "./button";
import { cx } from "./cx";
import { Link } from "@/ui/link";

/** A time of the server in the time zone of the browser; `full` with the time of day. */
export function Time({ at, full, className }: { at: string | null | undefined; full?: boolean; className?: string }) {
  if (!at) return <None />;
  return (
    <time dateTime={at} title={fullTime(at)} className={cx("tabular-nums", className)}>
      {full ? fullTime(at) : shortTime(at)}
    </time>
  );
}

/** Nothing to show in a cell. */
export const None = () => (
  <span className="text-muted">
    <span aria-hidden="true">–</span>
    <span className="sr-only">{t("ui.none")}</span>
  </span>
);

export const Code = ({ children, className }: { children: ReactNode; className?: string }) => (
  <code className={cx("font-mono text-[0.92em]", className)}>{children}</code>
);

/** How long the word about a copy stays; a failure is read longer than a success. */
const SAID_MS = { copied: 1_500, failed: 4_000 };

/**
 * Copies a text and says for a moment how it went. A browser refuses it without the permission, and outside a secure context it has no
 * clipboard at all.
 */
export function useCopy(): {
  state: keyof typeof SAID_MS | null;
  /** The word about the last copy, empty without one. */ said: string;
  copy: (text: string) => Promise<void>;
} {
  const [state, setState] = useState<keyof typeof SAID_MS | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout>>(undefined);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      clearTimeout(timer.current);
    };
  }, []);
  const copy = async (text: string) => {
    let next: keyof typeof SAID_MS = "copied";
    try {
      await navigator.clipboard.writeText(text);
    } catch (failure) {
      console.error("the text could not be copied", failure);
      next = "failed";
    }
    if (!mounted.current) return;
    clearTimeout(timer.current);
    setState(next);
    timer.current = setTimeout(() => setState(null), SAID_MS[next]);
  };
  return { state, said: state ? t(state === "copied" ? "ui.copied" : "ui.copyFailed") : "", copy };
}

/** `name` stands for a text that must not be read out or shown again, such as a secret; `label` is the whole name of the button. */
export function CopyButton({ text, name = text, label }: { text: string; name?: string; label?: string }) {
  const { state, said, copy } = useCopy();
  const copied = state === "copied";
  return (
    <span className="relative inline-flex">
      <Button
        look="ghost"
        label={copied ? t("ui.copied") : (label ?? `${t("common.copy")}: ${name}`)}
        icon={copied ? <Check /> : <Copy />}
        onClick={() => copy(text)}
        className="-my-2"
      />
      {/* the word tells everyone that it worked, not only those who see the sign change; it floats above the button, clear of
          the value, so the row
          around it keeps its width */}
      <output
        className={cx(
          "pointer-events-none absolute right-0 bottom-full z-20 mb-1 rounded-sm px-1.5 py-0.5 text-xs whitespace-nowrap text-surface empty:hidden",
          state === "failed" ? "bg-bad" : "bg-ink",
        )}
      >
        {said}
      </output>
    </span>
  );
}

/** A value that is read or copied exactly, such as an id, a hash or a path. */
/**
 * A value to copy, such as an address, a command or a setting. It takes a new line after a dot, a slash or an equals sign rather
 * than inside a word, and a part longer than the line still breaks; the break places are elements, so the copied text is the same.
 */
export const CopyText = ({ text, name, label, className }: { text: string; name?: string; label?: string; className?: string }) => (
  <span className={cx("inline-flex max-w-full items-center gap-1", className)}>
    <Code className="min-w-0 wrap-anywhere">
      {text.split(/(?<=[./=])/).map((part, index) => (
        <Fragment key={index}>
          {part}
          <wbr />
        </Fragment>
      ))}
    </Code>
    <CopyButton text={text} name={name} label={label} />
  </span>
);

/** The look of a link inside a text or a cell: the place to press is larger than its words and moves nothing around it. */
export function useLinkLook(): string {
  const { touch } = useKit();
  return cx("text-accent underline-offset-3 hover:underline", touch ? "-mx-2.5 px-2.5 py-4" : "py-1.5");
}

/**
 * A link inside a text or a cell; `inText`: it stands among the words of a sentence, where it shows by its line too, not by its
 * color alone.
 */
export function TextLink({
  href,
  children,
  className,
  inText,
  samePage,
}: {
  href: string;
  children: ReactNode;
  className?: string;
  inText?: boolean;
  /** Leads to the page it stands on with other data: the page keeps its place and what is open on it. */
  samePage?: boolean;
}) {
  return (
    <Link href={href} preserveState={samePage} preserveScroll={samePage} className={cx(useLinkLook(), inText && "underline", className)}>
      {children}
    </Link>
  );
}

/** The address of evidence: a link for a web address, else its text. */
export function Evidence({ address }: { address: string | null | undefined }) {
  const look = useLinkLook();
  if (!address) return <None />;
  if (!isHttp(address)) return <span className="break-all">{address}</span>;
  return (
    <a href={address} rel="noopener noreferrer" className={cx(look, "break-all")}>
      {address}
    </a>
  );
}
