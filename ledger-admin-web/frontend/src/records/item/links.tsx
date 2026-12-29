// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { stateLabel } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import { ButtonLink } from "@/ui/button";
import { Parts } from "@/ui/parts";
import { Status } from "@/ui/status";
import { Code, None } from "@/ui/text";

/** The records of one kind that this one is linked to. */
export interface LinkGroup {
  title: string;
  items: { entity: string; id: string; note?: ReactNode; title?: string | null; state?: string | null }[];
  /** The list of the console that is narrowed to these records, for filtering and sorting them. */
  list?: string;
}

/** The linked records, the kinds apart: each kind in a tab of its own, with what each one is and where it stands. */
export function RecordLinks({ groups: given }: { groups: LinkGroup[] }) {
  const groups = given.filter((group) => group.items.length > 0);
  const [only] = groups;
  if (!only) return null;
  if (groups.length === 1) {
    return (
      <div className="space-y-3">
        {/* without tabs, the kind is still named */}
        <p className="text-sm text-muted">
          {only.title} <span className="tabular-nums">{only.items.length}</span>
        </p>
        <Group group={only} />
      </div>
    );
  }
  return <Parts inside parts={groups.map((group) => ({ key: group.title, title: group.title, count: group.items.length, content: <Group group={group} /> }))} />;
}

function Group({ group }: { group: LinkGroup }) {
  const { Records } = useKit();
  const { linkedRecords = [] } = useProps<{ linkedRecords?: { entity: string; id: string; title: string; state: string }[] }>();
  const records = new Map(linkedRecords.map((one) => [`${one.entity} ${one.id}`, one]));
  const rows = group.items.map((one) => ({ ...one, record: one.title && one.state ? { title: one.title, state: one.state } : records.get(`${one.entity} ${one.id}`) }));
  type Row = (typeof rows)[number];
  const title = (one: Row) => one.record?.title ?? one.id;
  const state = (one: Row) => (one.record ? <Status state={one.record.state}>{stateLabel(one.entity, one.record.state)}</Status> : <None />);
  return (
    <>
      {group.list && <ButtonLink href={group.list}>{t("item.openList")}</ButtonLink>}
      <Records
        name="item-links"
        label={t("item.links")}
        rows={rows}
        rowKey={(one) => `${one.entity} ${one.id}`}
        href={(one) => recordHref(one.entity, one.id)}
        columns={[
          { key: "title", header: t("col.title"), main: true, cell: title },
          { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.id}</Code> },
          // only a relation says more than the tab does, such as its direction
          { key: "relation", header: t("item.relation"), hidden: !rows.some((one) => one.note != null && one.note !== ""), cell: (one) => one.note },
          { key: "state", header: t("common.status"), essential: true, cell: state },
        ]}
        item={(one) => ({ title: title(one), subtitle: one.id, status: state(one), facts: [one.note] })}
        empty={null}
      />
    </>
  );
}
