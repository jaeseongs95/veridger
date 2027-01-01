// SPDX-License-Identifier: AGPL-3.0-or-later
// Who did something and the link to a record: also for pages that show no text of a record, so these stand apart from the parts
// that draw Markdown.
import type { ReactNode } from "react";
import { useNames } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import { cx } from "@/ui/cx";
import { None, TextLink } from "@/ui/text";

/** The session that did something: its name, the id as help. An id without a name is long and takes more lines. */
export function Who({
  id,
  at,
  className = "max-w-full",
}: {
  id: string | null | undefined;
  at?: string | number | null;
  className?: string;
}) {
  const names = useNames();
  if (!id) return <None />;
  return (
    <span title={id} className={cx("inline-block align-bottom whitespace-normal break-words", className)}>
      {names.session(id, at)}
    </span>
  );
}

/** The number of a record as a link to its page, with its title or its state behind it. */
export const RecordLink = ({ entity, id, children, inText }: { entity: string; id: string; children?: ReactNode; inText?: boolean }) => {
  const page = recordHref(entity, id);
  return (
    <span className="inline-flex flex-wrap items-center gap-x-2.5">
      {page ? (
        <TextLink href={page} className="font-mono text-[0.92em] whitespace-nowrap" inText={inText}>
          {id}
        </TextLink>
      ) : (
        <span className="font-mono text-[0.92em]">{id}</span>
      )}
      {children}
    </span>
  );
};
