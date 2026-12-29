// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ReactNode } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { stateLabel } from "@/lib/labels";
import { recordHref } from "@/lib/links";
import { Status } from "@/ui/status";
import { Code, None } from "@/ui/text";

/** The records of one kind that this one is linked to. */
export interface LinkGroup {
  title: string;
  items: { entity: string; id: string; note?: ReactNode; title?: string | null; state?: string | null }[];
}

/** The linked records of every kind in one list, with what each one is and where it stands. */
export function RecordLinks({ groups }: { groups: LinkGroup[] }) {
  const { Records } = useKit();
  const { linkedRecords = [] } = useProps<{ linkedRecords?: { entity: string; id: string; title: string; state: string }[] }>();
  const records = new Map(linkedRecords.map((one) => [`${one.entity} ${one.id}`, one]));
  const rows = groups.flatMap((group) => group.items.map((one) => ({ ...one, group: group.title, record: one.title && one.state ? { title: one.title, state: one.state } : records.get(`${one.entity} ${one.id}`) })));
  type Row = (typeof rows)[number];
  const title = (one: Row) => one.record?.title ?? one.id;
  const state = (one: Row) => (one.record ? <Status state={one.record.state}>{stateLabel(one.entity, one.record.state)}</Status> : <None />);
  const relation = (one: Row) => (
    <span className="text-muted">
      {one.group} {one.note}
    </span>
  );
  return (
    <Records
      name="item-links"
      label={t("item.links")}
      rows={rows}
      rowKey={(one) => `${one.group} ${one.entity} ${one.id}`}
      href={(one) => recordHref(one.entity, one.id)}
      columns={[
        { key: "title", header: t("col.title"), main: true, cell: title },
        { key: "id", header: t("col.id"), cell: (one) => <Code className="text-muted">{one.id}</Code> },
        { key: "relation", header: t("item.relation"), cell: relation },
        { key: "state", header: t("common.status"), cell: state },
      ]}
      item={(one) => ({ title: title(one), subtitle: one.id, status: state(one), facts: [relation(one)] })}
      empty={null}
    />
  );
}
