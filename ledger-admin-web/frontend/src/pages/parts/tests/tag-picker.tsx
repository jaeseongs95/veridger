// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import { t } from "@/lib/i18n";
import { Choice, FieldGroup, Input } from "@/ui/field";
import { Badge } from "@/ui/status";
import { Code, TextLink } from "@/ui/text";
import type { TagChoice } from "./types";

/** The tags of a case as a list of checks that a search narrows by name or code. A hidden tag stays chosen. */
export function TagPicker({ choices, chosen, onChange, error, manageHref }: { choices: TagChoice[]; chosen: string[]; onChange: (tags: string[]) => void; error?: string; manageHref: string }) {
  const [search, setSearch] = useState("");
  // a syllable that is being composed does not narrow the list yet
  const [composing, setComposing] = useState<string | null>(null);
  const wanted = (composing ?? search).trim().toLowerCase();
  const shown = choices.filter((tag) => `${tag.name} ${tag.code}`.toLowerCase().includes(wanted));
  const selected = choices.filter((tag) => chosen.includes(tag.code)).length;
  return (
    <FieldGroup legend={t("tests.cases.tags")} hint={t(choices.length ? "tests.cases.tagsHelp" : "tests.cases.tagsNone")}>
      {choices.length === 0 ? (
        <p>
          <TextLink href={manageHref}>{t("tests.cases.tagsManage")}</TextLink>
        </p>
      ) : (
        <>
          <Input
            aria-label={t("tests.cases.tagsSearch")}
            placeholder={t("tests.cases.tagsSearch")}
            value={search}
            maxLength={200}
            onChange={(event) => setSearch(event.target.value)}
            onCompositionStart={() => setComposing(search)}
            onCompositionEnd={() => setComposing(null)}
            // Enter in the search box must not save the case
            onKeyDown={(event) => event.key === "Enter" && event.preventDefault()}
          />
          <div className="max-h-60 overflow-y-auto rounded-md border px-3 py-1">
            {shown.map((tag) => (
              <Choice
                key={tag.code}
                name="tags"
                checked={chosen.includes(tag.code)}
                onChange={(event) => onChange(event.target.checked ? [...chosen, tag.code] : chosen.filter((code) => code !== tag.code))}
                label={
                  <span className="flex flex-wrap items-center gap-x-2">
                    {tag.name}
                    <Code className="text-muted">{tag.code}</Code>
                    {tag.retired && <Badge>{t("tests.tagState.RETIRED")}</Badge>}
                  </span>
                }
              />
            ))}
          </div>
          <p role="status" className="text-xs text-muted">
            {t("tests.cases.tagsCount", selected, shown.length, choices.length)}
          </p>
        </>
      )}
      {error && (
        <p role="alert" className="text-sm text-bad">
          {error}
        </p>
      )}
    </FieldGroup>
  );
}
