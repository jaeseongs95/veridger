// SPDX-License-Identifier: AGPL-3.0-or-later
// A tablet and a desktop: the groups at the left, the codes of the chosen one at the right. A phone has its own page.
import { Plus } from "lucide-react";
import { useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { useCodeDialogs } from "@/pages/parts/codes/dialogs";
import { CodeList } from "@/pages/parts/codes/list";
import type { CodesProps } from "@/pages/parts/codes/types";
import { cx } from "@/ui/cx";

export default function CodesPage() {
  const { Page, touch } = useKit();
  const { codes, groups } = useProps<CodesProps>();
  const [group, setGroup] = useState<string | null>(groups[0] ?? null);
  const { add, edit, changeState, dialogs } = useCodeDialogs();
  const entries = [
    ...groups.map((one) => ({ value: one as string | null, name: label("codeGroup", one) })),
    { value: null, name: t("codes.filter.all") },
  ];
  return (
    <Page
      title={t("nav.codes")}
      description={t("codes.intro")}
      primary={{ label: t("codes.modal.addTitle"), icon: <Plus />, onSelect: () => add(group ?? groups[0] ?? "") }}
    >
      <div className="grid grid-cols-[11.25rem_minmax(0,1fr)] items-start gap-5 max-[30rem]:grid-cols-1">
        <nav aria-label={t("codes.filter.groupLabel")}>
          <ul className="space-y-0.5">
            {entries.map((entry) => (
              <li key={entry.value ?? ""}>
                <button
                  type="button"
                  aria-current={entry.value === group ? "true" : undefined}
                  onClick={() => setGroup(entry.value)}
                  className={cx(
                    "flex w-full items-center gap-2 rounded-md px-3 text-left hover:bg-hover aria-[current]:bg-accent-soft aria-[current]:font-medium aria-[current]:text-accent",
                    touch ? "min-h-11" : "min-h-8 text-sm",
                  )}
                >
                  <span className="min-w-0 flex-1 break-words">{entry.name}</span>
                  <span className="text-xs text-muted tabular-nums">
                    {codes.filter((code) => !entry.value || code.group === entry.value).length}
                  </span>
                </button>
              </li>
            ))}
          </ul>
        </nav>
        <CodeList group={group} edit={edit} changeState={changeState} />
      </div>
      {dialogs}
    </Page>
  );
}
