// SPDX-License-Identifier: AGPL-3.0-or-later
import { ChevronLeft } from "lucide-react";
import { type ReactNode, useState } from "react";
import { useKit } from "@/devices/kit";
import { useProps } from "@/lib/app";
import { ask } from "@/lib/ask";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href, recordHref } from "@/lib/links";
import { FooterPlace } from "@/ui/dialog-footer";
import { Button, ButtonLink } from "@/ui/button";
import { DialogFooter } from "@/ui/dialog-footer";
import { Field, Select, Textarea } from "@/ui/field";
import { takeFocus } from "@/ui/focus";
import { Form, usePageForm } from "@/ui/form";
import { Disclosure, Meter, Section } from "@/ui/layout";
import { Names, PAGE_ROWS, PageRows, useFew, useParts } from "@/ui/more";
import { Parts } from "@/ui/parts";
import { Notice, Status } from "@/ui/status";
import { useStepBack } from "@/ui/step-back";
import { Code, None, TextLink, Time } from "@/ui/text";
import { RecordLink, Who } from "./references";
import { WaivedNotice } from "./sections";
import type { CaseStanding, ItemPage, TestsCard } from "./types";

type Asked = TestsCard["asked"][number];

/**
 * The rows of one page of a list in the popup of the tests. The summary and the tabs stand above the list, so fewer rows than
 * in a tab of a record keep the pager on the screen: a row of a phone takes about twice the height of a row of a table.
 */
const POPUP_ROWS = { phone: 4, other: 7 };

function WithdrawForm({ asked, onSaved }: { asked: Asked; onSaved: () => void }) {
  const { statusChoices, withdrawOperationKey } = useProps<ItemPage>();
  const action =
    statusChoices.entity === "task"
      ? href("/tasks/cases/withdraw", { id: statusChoices.id })
      : `/issues/${encodeURIComponent(statusChoices.id)}/cases/withdraw`;
  const form = usePageForm(
    action,
    { reason: "" },
    { onSaved, hidden: { operationKey: withdrawOperationKey, historyId: asked.historyId, caseId: asked.caseId } },
  );
  return (
    <Form form={form} save={t("testsCard.asked.withdraw")}>
      <Field label={t("testsCard.asked.withdraw.reason")} hint={t("testsCard.asked.withdraw.reasonHint")} error={form.error("reason")}>
        {(control) => <Textarea {...control} {...form.bind("reason")} required minLength={10} maxLength={1000} />}
      </Field>
    </Form>
  );
}

/** Has the whole test scope read another milestone that the record is an item of. */
function MoveScope({ card }: { card: TestsCard }) {
  const { statusChoices, linkedMilestones, moveOperationKey } = useProps<ItemPage>();
  const targets = linkedMilestones.filter((one) => one.status === "ACTIVE" && one.id !== card.milestoneId);
  const action =
    statusChoices.entity === "task"
      ? href("/tasks/scope/move", { id: statusChoices.id })
      : `/issues/${encodeURIComponent(statusChoices.id)}/scope/move`;
  const form = usePageForm(
    action,
    { milestoneId: targets[0]?.id ?? "", reason: "" },
    { hidden: { operationKey: moveOperationKey, projectId: card.projectId } },
  );
  return (
    targets.length > 0 && (
      <Disclosure plain title={t("testsCard.move.title")}>
        <p className="text-sm text-muted">{t("testsCard.move.hint")}</p>
        {/* the buttons stay with the fields: at the foot of the dialog they would stand there while the part is folded */}
        <FooterPlace value={false}>
          <Form form={form} save={t("testsCard.move.save")}>
            <Field label={t("testsCard.move.target")} error={form.error("milestoneId")}>
              {(control) => (
                <Select {...control} {...form.bind("milestoneId")} options={targets.map((one) => ({ value: one.id, label: one.name }))} />
              )}
            </Field>
            <Field label={t("testsCard.move.reason")} error={form.error("reason")} optional>
              {(control) => <Textarea {...control} {...form.bind("reason")} maxLength={1000} />}
            </Field>
          </Form>
        </FooterPlace>
      </Disclosure>
    )
  );
}

/**
 * One page of the met or the unmet cases of the scope. The page holds the first of them; the server sends the others when the
 * person turns past those.
 */
function useScopeCases(first: CaseStanding[], total: number, met: boolean) {
  const { statusChoices } = useProps<ItemPage>();
  const { entity, id } = statusChoices;
  return useParts(first, total, async (from) => {
    const query = { met: String(met), from: String(from) };
    const address = entity === "task" ? href("/tasks/cases", { id, ...query }) : href(`/issues/${encodeURIComponent(id)}/cases`, query);
    const response = await ask(address, { headers: { Accept: "application/json" } });
    if (!response.ok) throw new Error(`the cases answered ${response.status}`);
    return (await response.json()) as CaseStanding[];
  });
}

/** What stands under a list of cases: its pager, and that a part of it could not be fetched. */
function Rest({ part }: { part: { more: ReactNode; failed: boolean } }) {
  return (
    <>
      {part.failed && (
        <Notice tone="bad" alert>
          {t("testsCard.casesFailed")}
        </Notice>
      )}
      {part.more}
    </>
  );
}

/** The cases that are met, by their number and what each is. */
function MetCases({ card }: { card: TestsCard }) {
  const part = useScopeCases(card.metCases, card.met, true);
  const titles = Object.fromEntries(part.shown.map((one) => [one.caseId, one.title]));
  return (
    <>
      <Cases paged title={t("testsCard.met")} ids={part.shown.map((one) => one.caseId)} titles={titles} />
      <Rest part={part} />
    </>
  );
}

/** The cases that are not met, each with where it stands. */
function UnmetCases({ card }: { card: TestsCard }) {
  const { Records } = useKit();
  const part = useScopeCases(card.unmetCases, card.unmet, false);
  const standing = (one: CaseStanding) => <Status state={one.standing}>{label("testStanding", one.standing)}</Status>;
  return (
    <>
      <Records
        paged
        name="tests-unmet"
        label={t("testsCard.unmet")}
        rows={part.shown}
        rowKey={(one) => one.caseId}
        href={(one) => recordHref("test_case", one.caseId)}
        columns={[
          { key: "standing", header: t("common.status"), essential: true, cell: standing },
          { key: "id", header: t("col.id"), cell: (one) => <Code>{one.caseId}</Code> },
          { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
        ]}
        item={(one) => ({ title: one.title, subtitle: one.caseId, status: standing(one) })}
        empty={<None />}
      />
      <Rest part={part} />
    </>
  );
}

const Heading = ({ children }: { children: ReactNode }) => <h3 className="pt-2 font-medium">{children}</h3>;

/** Cases that the card names by their number, each with what it is. */
function Cases({ title, ids, titles = {}, hint, paged }: { title: string; ids: string[]; titles?: Record<string, string>; hint?: string; paged?: boolean }) {
  const { Records } = useKit();
  const name = (id: string) => titles[id] ?? id;
  return (
    ids.length > 0 && (
      <>
        <Heading>{title}</Heading>
        {hint && <p className="text-sm text-muted">{hint}</p>}
        <Records
          paged={paged}
          name="tests-cases"
          label={title}
          rows={ids}
          rowKey={(id) => id}
          href={(id) => recordHref("test_case", id)}
          columns={[
            { key: "id", header: t("col.id"), cell: (id) => <Code className="text-muted">{id}</Code> },
            { key: "title", header: t("col.title"), main: true, cell: name },
          ]}
          item={(id) => ({ title: name(id), subtitle: id })}
          empty={null}
        />
      </>
    )
  );
}

/** What the links of a record name, such as a case or a tag, with what each case is and where it stands. */
function ScopeLinks({ card }: { card: TestsCard }) {
  const { Records } = useKit();
  type Link = TestsCard["links"][number];
  const [first] = card.links;
  // the same way of linking on every row is said once, above the list
  const uniform = card.links.every((one) => one.mode === first?.mode && one.kind === first?.kind);
  const how = (one: Link) => `${label("selectorMode", one.mode)} · ${label("selectorKind", one.kind)}`;
  const single = (one: Link) => one.kind === "CASE";
  const title = (one: Link) => (single(one) ? (card.caseTitles?.[one.pattern] ?? one.pattern) : one.pattern);
  const standings = new Map(Object.entries(card.linkStandings));
  // a linked case that is not counted says why, or the empty cell would leave the reader guessing
  const uncounted = new Map([
    ...card.outside.map((id) => [id, "testsCard.tab.outside"] as const),
    ...card.retired.map((id) => [id, "testsCard.links.retired"] as const),
  ]);
  const standing = (one: Link) => {
    if (!single(one)) return null;
    const found = standings.get(one.pattern);
    if (found) return <Status state={found}>{label("testStanding", found)}</Status>;
    const why = uncounted.get(one.pattern);
    return why ? <Status tone="neutral">{t(why)}</Status> : null;
  };
  const note = (one: Link) =>
    (one.itemText || one.recheck) && (
      <span className="inline-flex flex-wrap items-center gap-x-2">
        {one.itemText}
        {one.recheck && <Status tone="warn">{t("testsCard.recheck")}</Status>}
      </span>
    );
  return (
    <>
      {uniform && first && <p className="text-sm text-muted">{t("testsCard.links.all", how(first))}</p>}
      <Records
        name="tests-links"
        label={t("testsCard.links")}
        rows={card.links}
        rowKey={(one) => one.linkNo}
        href={(one) => (single(one) ? recordHref("test_case", one.pattern) : null)}
        columns={[
          {
            key: "id",
            header: t("col.id"),
            hidden: !card.links.some(single),
            cell: (one) => (single(one) ? <Code className="text-muted">{one.pattern}</Code> : null),
          },
          { key: "title", header: t("col.title"), main: true, cell: title },
          { key: "standing", header: t("common.status"), hidden: !card.links.some(standing), essential: true, cell: standing },
          { key: "how", header: t("testsCard.links.how"), hidden: uniform, cell: how },
          { key: "item", header: t("testsCard.tab.items"), hidden: !card.links.some(note), wrap: true, cell: note },
        ]}
        item={(one) => ({
          title: title(one),
          subtitle: single(one) ? one.pattern : undefined,
          status: standing(one),
          facts: [!uniform && how(one), note(one)],
        })}
        empty={null}
      />
    </>
  );
}

/** One entry of the card, with the way back to all of them. */
function One({ title, onBack, children }: { title: string; onBack: () => void; children: ReactNode }) {
  return (
    <div className="space-y-4">
      <Button ref={takeFocus} look="ghost" icon={<ChevronLeft />} onClick={onBack}>
        {t("testsCard.back")}
      </Button>
      <h3 className="font-semibold break-words">{title}</h3>
      {children}
    </div>
  );
}

/**
 * The test cases that have to pass before the work may be reported as done: how far they are, and then what is missing, the
 * items of the text, the other cases and the links, each in a tab of its own.
 */
export function Tests({ card }: { card: TestsCard }) {
  const [withdrawing, setWithdrawing] = useState<Asked | null>(null);
  const [opened, setOpened] = useState<{ asked?: number; item?: number; dropped?: string }>({});
  const { Records, device } = useKit();
  const step = useStepBack();
  const scope = card.supported && card.hasScope;
  const droppedItems = useFew(card.droppedItems, 5);
  const itemTexts = useFew(card.items, PAGE_ROWS);
  const asked = card.asked.find((one) => one.historyId === opened.asked);
  const item = card.items.find((one) => one.no === opened.item);
  const left = card.dropped.find((one) => one.caseId === opened.dropped);
  const answered = (one: Asked) => (
    <Status tone={one.met ? "good" : "bad"}>{t(one.met ? "testsCard.asked.met" : "testsCard.asked.missing")}</Status>
  );
  const itemStatus = (one: TestsCard["items"][number]) => <Status state={one.standing}>{label("itemStanding", one.standing)}</Status>;
  const close = () => step.back(() => setOpened({}));
  const closeWithdrawal = () => step.back(() => setWithdrawing(null));
  const detail = withdrawing ? (
    <One title={t("testsCard.asked.withdraw.of", withdrawing.caseId)} onBack={closeWithdrawal}>
      <p>{t("testsCard.asked.withdraw.body")}</p>
      <WithdrawForm asked={withdrawing} onSaved={closeWithdrawal} />
    </One>
  ) : asked ? (
    <One title={asked.title} onBack={close}>
      <p className="flex flex-wrap gap-x-4">
        <RecordLink entity="test_case" id={asked.caseId} /> {answered(asked)}
      </p>
      <p className="break-words whitespace-pre-line">{asked.reason}</p>
      <p className="text-muted">
        <Who id={asked.askedBy} at={asked.askedAt} className="max-w-48" /> · <Time at={asked.askedAt} />
      </p>
    </One>
  ) : item ? (
    <One title={`#${item.no}`} onBack={close}>
      <p className="break-words whitespace-pre-wrap">{item.text}</p>
      <p>{itemStatus(item)}</p>
      <Names
        items={item.caseIds.map((id) => (
          <RecordLink key={id} entity="test_case" id={id} />
        ))}
      />
    </One>
  ) : left ? (
    <One title={left.title} onBack={close}>
      <RecordLink entity="test_case" id={left.caseId} />
      <p className="break-words whitespace-pre-line">{left.reason}</p>
      <p className="text-muted">
        <Who id={left.droppedBy} at={left.droppedAt} className="max-w-48" /> · <Time at={left.droppedAt} />
      </p>
    </One>
  ) : null;
  const others = (scope ? card.met + card.outside.length + card.retired.length : 0) + card.dropped.length;
  const uncovered = card.items.every((one) => one.caseIds.length === 0);
  // the name of the tab says what is in it when it holds only the cases outside the milestone
  const onlyOutside = scope && card.outside.length === others;
  const overview = (
    <Section
      quiet
      id="tests"
      title={t("testsCard.title")}
      description={
        scope && (
          <>
            {t("testsCard.baseMilestone")}{" "}
            <TextLink inText href={href("/milestones/workspace", { project: card.projectId, milestoneId: card.milestoneId })}>
              {card.milestoneName}
            </TextLink>
          </>
        )
      }
    >
      {!card.supported && <p className="text-muted">{t("testsCard.spec")}</p>}
      {card.supported && !card.hasScope && <p className="text-muted">{t("testsCard.noScope")}</p>}
      {scope &&
        (card.members === 0 ? (
          <Status tone="warn">{t("testsCard.status.empty")}</Status>
        ) : (
          <div className="space-y-1.5">
            <p className="flex justify-between gap-4">
              <span className="font-medium">{t("tests.summary.met", card.met)}</span>
              <span className="text-muted">{t("tests.summary.unmet", card.unmet)}</span>
            </p>
            <Meter done={card.met} total={card.members} />
          </div>
        ))}
      {scope && card.milestoneLeft && <Notice tone="warn">{t("testsCard.milestoneLeft")}</Notice>}
      {/* a scope that reads another milestone has other ones to move to: the form starts anew */}
      {scope && <MoveScope key={card.milestoneId} card={card} />}
      {card.completionWaivers.map((waiver) => (
        <WaivedNotice key={waiver.waivedAt} title={t("testsCard.waived")} waiver={waiver} />
      ))}
      <Parts
        inside
        parts={[
          (card.asked.length > 0 || (scope && card.unmet > 0)) && {
            key: "tests-missing",
            title: t("testsCard.tab.missing"),
            count: card.asked.filter((one) => !one.met).length + (scope ? card.unmet : 0),
            content: (
              <>
                {card.asked.length > 0 && (
                  <>
                    <Heading>{t("testsCard.asked")}</Heading>
                    <p className="text-sm text-muted">{t("testsCard.asked.hint")}</p>
                    <Records
                      name="tests-asked"
                      label={t("testsCard.asked")}
                      rows={card.asked}
                      rowKey={(one) => one.historyId}
                      onOpen={(one) => setOpened({ asked: one.historyId })}
                      columns={[
                        { key: "id", header: t("col.id"), cell: (one) => <RecordLink entity="test_case" id={one.caseId} /> },
                        { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
                        { key: "met", header: t("common.status"), essential: true, cell: answered },
                        { key: "at", header: t("col.at"), desktopOnly: true, cell: (one) => <Time at={one.askedAt} /> },
                      ]}
                      item={(one) => ({ title: one.title, subtitle: one.caseId, status: answered(one) })}
                      actions={(one) => [{ label: t("testsCard.asked.withdraw.of", one.caseId), onSelect: () => setWithdrawing(one) }]}
                      empty={<None />}
                    />
                  </>
                )}
                {scope && card.unmet > 0 && (
                  <>
                    {/* alone in its tab, the list is named by the tab */}
                    {card.asked.length > 0 && <Heading>{t("testsCard.unmet")}</Heading>}
                    <UnmetCases card={card} />
                  </>
                )}
              </>
            ),
          },
          (card.items.length > 0 || card.droppedItems.length > 0) && {
            key: "tests-items",
            title: t("testsCard.tab.items"),
            count: card.items.length,
            content: (
              <>
                {card.items.length > 0 && uncovered && (
                  <>
                    {/* one sentence says it: a table would repeat it on every row */}
                    <p>{t("testsCard.items.uncovered", card.items.length)}</p>
                    <Disclosure title={t("testsCard.items.show")}>
                      <ul className="space-y-1">
                        {itemTexts.shown.map((one) => (
                          <li key={one.no} className="flex gap-3">
                            <span className="text-muted tabular-nums">{one.no}</span>
                            <span className="min-w-0 break-words">{one.text}</span>
                          </li>
                        ))}
                      </ul>
                      {itemTexts.more}
                    </Disclosure>
                  </>
                )}
                {card.items.length > 0 && !uncovered && (
                  <>
                    <Heading>{t("testsCard.items")}</Heading>
                    <Records
                      name="tests-items"
                      label={t("testsCard.items")}
                      rows={card.items}
                      rowKey={(one) => one.no}
                      onOpen={(one) => setOpened({ item: one.no })}
                      columns={[
                        { key: "no", header: t("col.no"), align: "end", cell: (one) => one.no },
                        { key: "standing", header: t("common.status"), essential: true, cell: itemStatus },
                        { key: "text", header: t("col.title"), main: true, cell: (one) => one.text },
                        {
                          key: "cases",
                          header: t("coverage.col.cases"),
                          align: "end",
                          cell: (one) => (one.caseIds.length > 0 ? one.caseIds.length : null),
                        },
                      ]}
                      item={(one) => ({
                        title: one.text,
                        subtitle: `#${one.no}`,
                        status: itemStatus(one),
                        facts: [one.caseIds.length > 0 && `${t("coverage.col.cases")} ${one.caseIds.length}`],
                      })}
                      empty={<None />}
                    />
                  </>
                )}
                {card.droppedItems.length > 0 && (
                  <>
                    <Heading>{t("testsCard.droppedItems")}</Heading>
                    <ul className="list-disc pl-5">
                      {droppedItems.shown.map((item) => (
                        <li key={item}>{item}</li>
                      ))}
                    </ul>
                    {droppedItems.more}
                  </>
                )}
              </>
            ),
          },
          others > 0 && {
            key: "tests-others",
            title: t(onlyOutside ? "testsCard.tab.outside" : "testsCard.tab.others"),
            count: others,
            content: (
              <>
                {scope && <MetCases card={card} />}
                {scope && <Cases title={t("testsCard.outside")} ids={card.outside} titles={card.caseTitles} />}
                {scope && (
                  <Cases title={t("testsCard.retired")} ids={card.retired} titles={card.caseTitles} hint={t("testsCard.retiredHint")} />
                )}
                {card.dropped.length > 0 && (
                  <>
                    <Heading>{t("testsCard.dropped")}</Heading>
                    <p className="text-sm text-muted">{t("testsCard.dropped.hint")}</p>
                    <Records
                      name="tests-dropped"
                      label={t("testsCard.dropped")}
                      rows={card.dropped}
                      rowKey={(one) => one.caseId}
                      onOpen={(one) => setOpened({ dropped: one.caseId })}
                      columns={[
                        { key: "id", header: t("col.id"), cell: (one) => <RecordLink entity="test_case" id={one.caseId} /> },
                        { key: "title", header: t("col.title"), main: true, cell: (one) => one.title },
                        { key: "at", header: t("col.at"), essential: true, cell: (one) => <Time at={one.droppedAt} /> },
                      ]}
                      item={(one) => ({ title: one.title, subtitle: one.caseId, facts: [<Time key="at" at={one.droppedAt} />] })}
                      empty={<None />}
                    />
                  </>
                )}
              </>
            ),
          },
          card.links.length > 0 && {
            key: "tests-links",
            // a short name: four tabs stand beside each other on a phone
            title: t("testsCard.tab.links"),
            count: card.links.length,
            content: <ScopeLinks card={card} />,
          },
        ]}
      />
      {/* the way out of the popup stands at its foot, not on a line of its own above what it was opened for */}
      {/* the foot is outside of what is hidden while one entry is read, so it goes away by itself then */}
      {!detail && (
        <DialogFooter>
          <ButtonLink href={href("/tests", { project: card.projectId })}>{t("testsCard.openCatalog")}</ButtonLink>
        </DialogFooter>
      )}
    </Section>
  );
  // the lists of the popup are short, so that their pager stays inside the popup
  return (
    <PageRows value={device === "phone" ? POPUP_ROWS.phone : POPUP_ROWS.other}>
      <div hidden={!!detail} onFocus={step.onFocus}>
        {overview}
      </div>
      {detail}
    </PageRows>
  );
}
