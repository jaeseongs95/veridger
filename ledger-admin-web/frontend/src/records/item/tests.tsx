// SPDX-License-Identifier: AGPL-3.0-or-later
import { type ReactNode, useState } from "react";
import { useProps } from "@/lib/app";
import { t } from "@/lib/i18n";
import { label } from "@/lib/labels";
import { href } from "@/lib/links";
import { Button, ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import { Field, Textarea } from "@/ui/field";
import { Form, usePageForm } from "@/ui/form";
import { Disclosure, Meter, Section } from "@/ui/layout";
import { Notice, Status } from "@/ui/status";
import { Code, Time } from "@/ui/text";
import { RecordLink, WaivedNotice, Who } from "./sections";
import type { ItemPage, TestsCard } from "./types";

type Asked = TestsCard["asked"][number];

function WithdrawForm({ asked, onSaved }: { asked: Asked; onSaved: () => void }) {
  const { statusChoices, withdrawOperationKey } = useProps<ItemPage>();
  const action = statusChoices.entity === "task" ? href("/tasks/cases/withdraw", { id: statusChoices.id }) : `/issues/${encodeURIComponent(statusChoices.id)}/cases/withdraw`;
  const form = usePageForm(action, { reason: "" }, { onSaved, hidden: { operationKey: withdrawOperationKey, historyId: asked.historyId, caseId: asked.caseId } });
  return (
    <Form form={form} save={t("testsCard.asked.withdraw")}>
      <Field label={t("testsCard.asked.withdraw.reason")} hint={t("testsCard.asked.withdraw.reasonHint")} error={form.error("reason")}>
        {(control) => <Textarea {...control} {...form.bind("reason")} required minLength={10} maxLength={1000} />}
      </Field>
    </Form>
  );
}

const Lines = ({ children }: { children: ReactNode }) => <ul className="divide-y rounded-lg border bg-surface">{children}</ul>;
const Line = ({ children }: { children: ReactNode }) => <li className="flex flex-wrap items-center gap-x-4 gap-y-1 px-4 py-2.5">{children}</li>;
const Heading = ({ children }: { children: ReactNode }) => <h3 className="pt-2 font-medium">{children}</h3>;

const Cases = ({ title, ids, hint }: { title: string; ids: string[]; hint?: string }) =>
  ids.length > 0 && (
    <>
      <Heading>{title}</Heading>
      {hint && <p className="text-sm text-muted">{hint}</p>}
      <p className="flex flex-wrap gap-x-4 gap-y-1">
        {ids.map((id) => (
          <RecordLink key={id} entity="test_case" id={id} />
        ))}
      </p>
    </>
  );

/** The test cases that have to pass before the work may be reported as done. */
export function Tests({ card }: { card: TestsCard }) {
  const [withdrawing, setWithdrawing] = useState<Asked | null>(null);
  const unmet = [...card.unmetPreview, ...card.unmetRest];
  const scope = card.supported && card.hasScope;
  const selectors = card.links.length > 0 && (
    <Disclosure title={`${t("testsCard.links")} ${card.links.length}`}>
      <ul className="space-y-2">
        {card.links.map((link) => (
          <li key={link.linkNo} className="flex flex-wrap items-center gap-x-3">
            <span className="text-muted">
              {label("selectorMode", link.mode)} · {label("selectorKind", link.kind)}
            </span>
            <Code>{link.pattern}</Code>
            {link.itemText && <span>{link.itemText}</span>}
            {link.recheck && <Status tone="warn">{t("testsCard.recheck")}</Status>}
          </li>
        ))}
      </ul>
    </Disclosure>
  );
  return (
    <Section
      id="tests"
      title={t("testsCard.title")}
      description={
        scope && (
          <>
            {t("milestones.column")}{" "}
            <a className="text-accent hover:underline" href={href("/milestones/workspace", { project: card.projectId, milestoneId: card.milestoneId })}>
              {card.milestoneName}
            </a>
          </>
        )
      }
      actions={<ButtonLink href={href("/tests", { project: card.projectId })}>{t("testsCard.openCatalog")}</ButtonLink>}
    >
      {!card.supported && <p className="text-muted">{t("testsCard.spec")}</p>}
      {card.supported && !card.hasScope && <p className="text-muted">{t("testsCard.noScope")}</p>}
      {scope &&
        (card.members === 0 ? (
          <Status tone="warn">{t("testsCard.status.empty")}</Status>
        ) : (
          <div className="max-w-120 space-y-1.5">
            <p className="flex justify-between gap-4">
              <span className="font-medium">{t("tests.summary.met", card.met)}</span>
              <span className="text-muted">{t("tests.summary.unmet", card.unmet)}</span>
            </p>
            <Meter done={card.met} total={card.members} />
          </div>
        ))}
      {scope && card.milestoneLeft && <Notice tone="warn">{t("testsCard.milestoneLeft")}</Notice>}
      {card.asked.length > 0 && (
        <>
          <Heading>{t("testsCard.asked")}</Heading>
          <p className="text-sm text-muted">{t("testsCard.asked.hint")}</p>
          <Lines>
            {card.asked.map((asked) => (
              <Line key={asked.historyId}>
                <RecordLink entity="test_case" id={asked.caseId}>
                  {asked.title}
                </RecordLink>
                <Status tone={asked.met ? "good" : "bad"}>{t(asked.met ? "testsCard.asked.met" : "testsCard.asked.missing")}</Status>
                <Button className="ml-auto" onClick={() => setWithdrawing(asked)}>
                  {t("testsCard.asked.withdraw")}
                </Button>
                <p className="basis-full whitespace-pre-line text-muted">
                  <Who id={asked.askedBy} at={asked.askedAt} className="max-w-48" /> · <Time at={asked.askedAt} /> · {asked.reason}
                </p>
              </Line>
            ))}
          </Lines>
        </>
      )}
      {scope && unmet.length > 0 && (
        <>
          <Heading>{t("testsCard.unmet")}</Heading>
          <Lines>
            {unmet.map((one) => (
              <Line key={one.caseId}>
                <Status state={one.standing} className="w-24">
                  {label("testStanding", one.standing)}
                </Status>
                <RecordLink entity="test_case" id={one.caseId}>
                  {one.title}
                </RecordLink>
              </Line>
            ))}
          </Lines>
        </>
      )}
      {card.items.length > 0 && (
        <>
          <Heading>{t("testsCard.items")}</Heading>
          <Lines>
            {card.items.map((item) => (
              <Line key={item.no}>
                <Status state={item.standing} className="w-24">
                  {label("itemStanding", item.standing)}
                </Status>
                <span className="min-w-0 flex-1 basis-60">
                  {item.no}. {item.text}
                </span>
                {item.caseIds.map((id) => (
                  <RecordLink key={id} entity="test_case" id={id} />
                ))}
              </Line>
            ))}
          </Lines>
        </>
      )}
      {scope && <Cases title={t("testsCard.met")} ids={card.metCases} />}
      {scope && <Cases title={t("testsCard.outside")} ids={card.outside} />}
      {scope && <Cases title={t("testsCard.retired")} ids={card.retired} hint={t("testsCard.retiredHint")} />}
      {card.droppedItems.length > 0 && (
        <>
          <Heading>{t("testsCard.droppedItems")}</Heading>
          <ul className="list-disc pl-5">
            {card.droppedItems.map((item) => (
              <li key={item}>{item}</li>
            ))}
          </ul>
        </>
      )}
      {card.dropped.length > 0 && (
        <>
          <Heading>{t("testsCard.dropped")}</Heading>
          <p className="text-sm text-muted">{t("testsCard.dropped.hint")}</p>
          <Lines>
            {card.dropped.map((one) => (
              <Line key={one.caseId}>
                <RecordLink entity="test_case" id={one.caseId}>
                  {one.title}
                </RecordLink>
                <p className="basis-full whitespace-pre-line text-muted">
                  <Who id={one.droppedBy} at={one.droppedAt} className="max-w-48" /> · <Time at={one.droppedAt} /> · {one.reason}
                </p>
              </Line>
            ))}
          </Lines>
        </>
      )}
      {selectors}
      {card.completionWaivers.map((waiver) => (
        <WaivedNotice key={waiver.waivedAt} title={t("testsCard.waived")} waiver={waiver} />
      ))}
      <Dialog open={withdrawing !== null} onClose={() => setWithdrawing(null)} title={t("testsCard.asked.withdraw.of", withdrawing?.caseId)} description={t("testsCard.asked.withdraw.body")}>
        {withdrawing && <WithdrawForm asked={withdrawing} onSaved={() => setWithdrawing(null)} />}
      </Dialog>
    </Section>
  );
}
