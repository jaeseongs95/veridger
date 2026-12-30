// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import { Code, TextLink } from "@/ui/text";

/** The record a row is about: its kind, and its number as a link when it has a page. */
export function Target({ entity, id, page = recordHref(entity, id) }: { entity: string; id: string; page?: string | null }) {
  return (
    <span className="inline-flex max-w-full items-center gap-2 whitespace-nowrap">
      <span className="text-muted @max-3xl:text-xs">{label("entity", entity)}</span>
      {page ? (
        <TextLink href={page} className="font-mono text-[0.92em]">
          {id}
        </TextLink>
      ) : (
        <Code>{id}</Code>
      )}
    </span>
  );
}

/** A target of a verification, which may be gone. */
export const FoundTarget = ({ target }: { target: { entity: string; id: string; found: boolean } }) => (
  <span className="inline-flex flex-wrap items-center gap-x-2">
    <Target entity={target.entity} id={target.id} page={target.found ? recordHref(target.entity, target.id) : null} />
    {!target.found && <span className="text-sm text-muted">{t("verifications.targetMissing")}</span>}
  </span>
);
