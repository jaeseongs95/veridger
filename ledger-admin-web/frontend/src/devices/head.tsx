// SPDX-License-Identifier: AGPL-3.0-or-later
// The head of a page on a tablet and a desktop.
import { Head } from "@inertiajs/react";
import { ChevronRight } from "lucide-react";
import { t } from "@/lib/i18n";
import { Button, ButtonLink, type Look } from "@/ui/button";
import { cx } from "@/ui/cx";
import { type Action, Menu } from "@/ui/menu";
import { Title } from "@/ui/more";
import { type PageProps, useKit } from "./kit";
import { Link } from "@/ui/link";

export function ActionButton({ action, look }: { action: Action; look?: Look }) {
  const style = look ?? (action.danger ? "danger" : "secondary");
  return action.href ? (
    <ButtonLink href={action.href} plain={action.plain} look={style} icon={action.icon}>
      {action.label}
    </ButtonLink>
  ) : (
    <Button look={style} icon={action.icon} onClick={action.onSelect} disabled={action.disabled}>
      {action.label}
    </Button>
  );
}

export function PageHead({ title, subtitle, description, back, badges, primary, actions = [], shown }: PageProps & { /** How many of the other actions stand beside the first. */ shown: number }) {
  const { touch } = useKit();
  const others = actions.filter((action): action is Action => !!action);
  // something that destroys waits in the menu, away from what people come here to do; a menu for one other action would only hide it
  const plain = primary ? others.filter((action) => !action.danger) : others;
  const beside = others.length === plain.length && others.length <= shown + 1 ? others : plain.slice(0, shown);
  return (
    <header className="space-y-2">
      <Head title={title} />
      {back && (
        <nav aria-label={t("nav.location")} className="flex items-center gap-1 text-sm text-muted">
          <Link href={back.href} className={cx("inline-flex items-center underline-offset-3 hover:text-ink hover:underline", touch ? "min-h-11 min-w-11" : "min-h-6 min-w-6")}>
            {back.label}
          </Link>
          {subtitle && (
            <>
              <ChevronRight aria-hidden="true" className="size-3.5" />
              <span aria-current="page">{subtitle}</span>
            </>
          )}
        </nav>
      )}
      <div className="flex flex-wrap items-start gap-x-4 gap-y-3">
        <div className="flex min-h-8 min-w-0 flex-1 basis-80 flex-wrap items-center gap-x-3 gap-y-1.5">
          <Title key={title} className="text-xl font-semibold tracking-tight">
            {title}
          </Title>
          {!back && subtitle && <span className="text-muted">{subtitle}</span>}
          {badges}
        </div>
        {(primary || others.length > 0) && (
          <div className="flex flex-wrap items-center gap-2">
            {beside.map((action) => (
              <ActionButton key={action.label} action={action} />
            ))}
            {primary && <ActionButton action={primary} look="primary" />}
            <Menu actions={others.filter((action) => !beside.includes(action))} />
          </div>
        )}
      </div>
      {description && <p className="max-w-[80ch] text-muted">{description}</p>}
    </header>
  );
}
