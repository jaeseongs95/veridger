// SPDX-License-Identifier: AGPL-3.0-or-later
import { Link } from "@inertiajs/react";
import { Check, Copy } from "lucide-react";
import { type ReactNode, useState } from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import { fullTime, shortTime } from "@/lib/format";
import { useKit } from "@/devices/kit";
import { t } from "@/lib/i18n";
import { isHttp } from "@/lib/links";
import { Button } from "./button";
import { cx } from "./cx";

/** Text that a person or an agent wrote in Markdown. HTML in it is shown as text, and only web and page addresses are links. */
export function Markdown({ text, className }: { text: string | null | undefined; className?: string }) {
  if (!text?.trim()) return <p className="text-muted">{t("item.noContent")}</p>;
  return (
    <div className={cx("prose max-w-[80ch]", className)}>
      <ReactMarkdown
        remarkPlugins={[remarkGfm]}
        components={{
          a: ({ href, children }) =>
            isHttp(href) ? (
              <a href={href} rel="noopener noreferrer">
                {children}
              </a>
            ) : (
              <>{children}</>
            ),
          img: ({ alt }) => <>{alt}</>,
        }}
      >
        {text}
      </ReactMarkdown>
    </div>
  );
}

/** A time of the server in the time zone of the browser; `full` with the time of day. */
export function Time({ at, full, className }: { at: string | null | undefined; full?: boolean; className?: string }) {
  if (!at) return <None />;
  return (
    <time dateTime={at} title={fullTime(at)} className={cx("whitespace-nowrap tabular-nums", className)}>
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

/** `name` stands for a text that must not be read out or shown again, such as a secret. */
export function CopyButton({ text, name = text }: { text: string; name?: string }) {
  const [copied, setCopied] = useState(false);
  const copy = async () => {
    await navigator.clipboard.writeText(text);
    setCopied(true);
    setTimeout(() => setCopied(false), 1500);
  };
  return <Button look="ghost" label={copied ? t("ui.copied") : `${t("common.copy")}: ${name}`} icon={copied ? <Check /> : <Copy />} onClick={copy} className="-my-2" />;
}

/** A value that is read or copied exactly, such as an id, a hash or a path. */
export const CopyText = ({ text, name, className }: { text: string; name?: string; className?: string }) => (
  <span className={cx("inline-flex max-w-full items-center gap-1", className)}>
    <Code className="min-w-0 break-all">{text}</Code>
    <CopyButton text={text} name={name} />
  </span>
);

/** A link inside a text or a cell. */
export function TextLink({ href, children, className }: { href: string; children: ReactNode; className?: string }) {
  const { touch } = useKit();
  return (
    <Link href={href} className={cx("text-accent underline-offset-3 hover:underline", touch ? "py-2.5" : "py-0.5", className)}>
      {children}
    </Link>
  );
}

/** The address of evidence: a link for a web address, else its text. */
export const Evidence = ({ address }: { address: string | null | undefined }) =>
  !address ? (
    <None />
  ) : isHttp(address) ? (
    <a href={address} rel="noopener noreferrer" className="break-all text-accent underline-offset-3 hover:underline">
      {address}
    </a>
  ) : (
    <span className="break-all">{address}</span>
  );
