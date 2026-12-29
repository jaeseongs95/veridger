// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { RecordLink } from "@/records/item/sections";
import { Disclosure, Section } from "@/ui/layout";
import { useFew } from "@/ui/more";
import { Badge, Status } from "@/ui/status";
import { Code } from "@/ui/text";

export interface ChainEntry {
  id: string;
  title: string;
  status: string;
  depth: number;
}

export interface Chain {
  entries: ChainEntry[];
  current: string | null;
  truncated: boolean;
}

/** The records of one chain in order; the one of the page is not a link. */
function Entries({ entries, current, titles }: { entries: ChainEntry[]; current: string | null; titles?: boolean }) {
  return (
    <ol className="space-y-2 border-l pl-4">
      {entries.map((entry) => (
        <li key={entry.id} aria-current={entry.depth === 0 ? "true" : undefined} className="flex flex-wrap items-center gap-x-3 gap-y-1">
          {entry.depth === 0 ? <Code className="font-semibold">{entry.id}</Code> : <RecordLink entity="adr" id={entry.id} />}
          <Status state={entry.status}>{label("adrStatus", entry.status)}</Status>
          {titles && <span>{entry.title}</span>}
          {entry.id === current && <Badge tone="good">{t("adr.chainCurrent")}</Badge>}
          {entry.depth === 0 && <span className="text-sm text-muted">{t("adr.chainThis")}</span>}
        </li>
      ))}
    </ol>
  );
}

/** What the record replaced and what replaced it; a long chain shows its near part and folds the rest. */
export function AdrChain({ chain, near, folded, supersedes }: { chain: Chain; near: ChainEntry[]; folded: boolean; supersedes: string[] }) {
  const { shown, more } = useFew(supersedes, 5);
  return (
    <Section quiet title={t("adr.chain")}>
      {chain.entries.length === 1 ? <p className="text-muted">{t("adr.chainNone")}</p> : <Entries entries={near} current={chain.current} />}
      {folded && (
        <Disclosure title={t("adr.chainAll")}>
          <Entries entries={chain.entries} current={chain.current} titles />
          {chain.truncated && <p className="mt-3 text-sm text-muted">{t("adr.chainTruncated")}</p>}
        </Disclosure>
      )}
      {supersedes.length > 0 && (
        <>
          <h3 className="pt-2 font-medium">{t("adr.supersedes")}</h3>
          <ul className="space-y-1">
            {shown.map((id) => (
              <li key={id}>
                <RecordLink entity="adr" id={id} />
              </li>
            ))}
          </ul>
          {more}
        </>
      )}
    </Section>
  );
}
