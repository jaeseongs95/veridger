// SPDX-License-Identifier: AGPL-3.0-or-later
import { X } from "lucide-react";
import { useState } from "react";
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Choice, FieldGroup, Input } from "@/ui/field";
import { Disclosure } from "@/ui/layout";
import { Badge } from "@/ui/status";
import { Code, TextLink } from "@/ui/text";
import type { TagChoice } from "./types";

/**
 * The tags of a case: the chosen ones stand in sight, and the list of all of them, which a search narrows by name or code, opens on
 * request, so that the form has no list that scrolls inside it until tags are being chosen. A hidden tag stays chosen.
 */
/** A search of a list of choices: a syllable that is being composed does not narrow it yet, and Enter does not save the form. */
export function useChoiceSearch(label: string) {
  const [search, setSearch] = useState("");
  const [composing, setComposing] = useState<string | null>(null);
  const input = (
    <Input
      aria-label={label}
      placeholder={label}
      value={search}
      maxLength={200}
      onChange={(event) => setSearch(event.target.value)}
      onCompositionStart={() => setComposing(search)}
      onCompositionEnd={() => setComposing(null)}
      // Enter in the search box must not save the case
      onKeyDown={(event) => event.key === "Enter" && event.preventDefault()}
    />
  );
  return { wanted: (composing ?? search).trim().toLowerCase(), input };
}

export function TagPicker({ choices, chosen, onChange, error, manageHref }: { choices: TagChoice[]; chosen: string[]; onChange: (tags: string[]) => void; error?: string; manageHref: string }) {
  const { wanted, input } = useChoiceSearch(t("tests.cases.tagsSearch"));
  const shown = choices.filter((tag) => `${tag.name} ${tag.code}`.toLowerCase().includes(wanted));
  const selected = choices.filter((tag) => chosen.includes(tag.code));
  const without = (code: string) => chosen.filter((one) => one !== code);
  return (
    // a fieldset is at least as wide as its longest chip unless it is told otherwise, and widened the whole form
    <FieldGroup className="min-w-0 grid-cols-[minmax(0,1fr)]" legend={t("tests.cases.tags")} hint={t(choices.length ? "tests.cases.tagsHelp" : "tests.cases.tagsNone")}>
      {choices.length === 0 ? (
        <p>
          <TextLink href={manageHref}>{t("tests.cases.tagsManage")}</TextLink>
        </p>
      ) : (
        <>
          {selected.length > 0 && (
            <ul className="flex flex-wrap gap-2">
              {selected.map((tag) => (
                <li key={tag.code} className="inline-flex min-w-0 max-w-full items-center rounded-md bg-sunken pl-2.5 text-sm">
                  <span className="truncate" title={tag.name}>
                    {tag.name}
                  </span>
                  <Button look="ghost" icon={<X />} label={t("tests.cases.unchoose", tag.name)} onClick={() => onChange(without(tag.code))} />
                </li>
              ))}
            </ul>
          )}
          <Disclosure plain title={t("tests.cases.tagsChoose")}>
            <div className="grid gap-3">
              {input}
              {/* half of the screen, in two columns where they fit, so that many tags are seen at once */}
              <div className="grid max-h-[50dvh] content-start overflow-y-auto rounded-md border px-3 py-1 sm:grid-cols-2 sm:gap-x-4">
                {shown.map((tag) => (
                  <Choice
                    key={tag.code}
                    name="tags"
                    checked={chosen.includes(tag.code)}
                    onChange={(event) => onChange(event.target.checked ? [...chosen, tag.code] : without(tag.code))}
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
                {t("tests.cases.tagsCount", selected.length, shown.length, choices.length)}
              </p>
            </div>
          </Disclosure>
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
