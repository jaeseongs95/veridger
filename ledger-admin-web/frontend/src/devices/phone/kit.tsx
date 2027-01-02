// SPDX-License-Identifier: AGPL-3.0-or-later
import { Head, usePage } from "@inertiajs/react";
import { ChevronDown, ChevronLeft, ChevronRight, LayoutGrid, SlidersHorizontal } from "lucide-react";
import { type ReactNode, useEffect, useId, useState } from "react";
import { askedFor } from "@/lib/asked";
import { t } from "@/lib/i18n";
import { holdComposingEnter } from "@/lib/ime";
import type { Query } from "@/lib/links";
import { SearchBox } from "@/records/controls";
import { useDates } from "@/records/dates";
import { chosenOf, isActive, useFilters, valueText, withAsked } from "@/records/filters";
import { Pager } from "@/records/pager";
import { Button, ButtonLink } from "@/ui/button";
import { Choices } from "@/ui/choices";
import { cx } from "@/ui/cx";
import { Dialog } from "@/ui/dialog";
import { DialogFooter } from "@/ui/dialog-footer";
import { Choice, Field, Input, Select } from "@/ui/field";
import { type Action, Menu } from "@/ui/menu";
import { Title, useRows } from "@/ui/more";
import { MultiSelect } from "@/ui/multi-select";
import { PageRefusal } from "@/ui/refusal";
import { Detail } from "../detail";
import { Finder } from "../finder";
import type { Filter, FiltersProps, Kit, PageProps, RecordsProps } from "../kit";
import { type NavItem, navHref, navLabel } from "../nav";
import { NavPanel } from "../nav-panel";
import { Flash, MAIN_ID, SkipLink, useNav, useProjectSwitch, useSettings } from "../shared";
import { Link } from "@/ui/link";

const BAR = ["overview", "issues", "tasks", "milestones"];

function Settings() {
  const { app } = useNav();
  const { themes, devices, help, signOut } = useSettings();
  const row = (label: string, actions: Action[]) => (
    <Menu
      label={label}
      actions={actions}
      trigger={
        <button type="button" className="flex min-h-11 w-full items-center gap-2 px-2">
          <span className="flex-1 text-left">{label}</span>
          <span className="text-muted">{actions.find((action) => action.checked)?.label}</span>
          <ChevronDown aria-hidden="true" className="size-4 text-muted" />
        </button>
      }
    />
  );
  return (
    <div className="border-t pt-3">
      {row(t("theme.label"), themes)}
      {row(t("viewMode.label"), devices)}
      <a href={help} className="flex min-h-11 items-center px-2">
        {t("ui.help")}
      </a>
      <a href={app.sourceUrl} className="flex min-h-11 items-center gap-2 px-2">
        <span className="flex-1">{t("ui.source")}</span>
        <span className="text-muted">{t("ui.version", app.version)}</span>
      </a>
      {app.signedIn && (
        <Button className="mt-2 w-full" onClick={signOut}>
          {t("nav.logout")}
        </Button>
      )}
    </div>
  );
}

function BottomBar({ openMenu }: { openMenu: () => void }) {
  const { groups, current, project } = useNav();
  const items = BAR.map((key) => groups.flatMap((group) => group.items).find((item) => item.key === key)).filter(
    (item): item is NavItem => !!item,
  );
  // a name is never broken or cut: the cells are equally wide and grow with the text, so items that do not fit side by side take
  // a second line. Where not even three fit side by side, the bar would take three lines or more and cover the page (and more
  // than the room below it), so there it stands at the end of the page instead
  const look =
    "flex min-h-14 flex-col items-center justify-center gap-1 py-1 text-xs whitespace-nowrap text-muted aria-[current]:font-medium aria-[current]:text-accent -outline-offset-2";
  return (
    <nav
      aria-label={t("nav.bottom.label")}
      className="fixed inset-x-0 bottom-0 z-30 max-[11.25em]:static grid grid-cols-[repeat(auto-fit,minmax(min(3.75rem,100%),1fr))] border-t bg-surface pb-[env(safe-area-inset-bottom)]"
    >
      {items.map((item) => (
        <Link key={item.key} href={navHref(item, project)} aria-current={item === current ? "page" : undefined} className={look}>
          <item.icon aria-hidden="true" className="size-5" />
          {navLabel(item)}
        </Link>
      ))}
      <button
        type="button"
        onClick={openMenu}
        aria-haspopup="dialog"
        aria-current={current && !items.includes(current) ? "true" : undefined}
        className={look}
      >
        <LayoutGrid aria-hidden="true" className="size-5" />
        {t("nav.bottom.menu")}
      </button>
    </nav>
  );
}

function Shell({ children }: { children: ReactNode }) {
  const [menu, setMenu] = useState(false);
  const { url } = usePage();
  useEffect(() => setMenu(false), [url]);
  return (
    <>
      <SkipLink />
      {children}
      <BottomBar openMenu={() => setMenu(true)} />
      <NavPanel open={menu} onClose={() => setMenu(false)} full footer={<Settings />} />
      <Flash className="fixed inset-x-3 bottom-[calc(4.25rem+env(safe-area-inset-bottom))] z-50" />
    </>
  );
}

/** The first page of a subject has the project under its name; a page below it has the way back. */
function Page({ title, subtitle, description, back, badges, primary, actions = [], tabs, children }: PageProps) {
  const button =
    primary &&
    (primary.href ? (
      <ButtonLink href={primary.href} plain={primary.plain} look="primary" icon={primary.icon} className={back ? undefined : "w-full"}>
        {primary.label}
      </ButtonLink>
    ) : (
      <Button
        look="primary"
        icon={primary.icon}
        onClick={primary.onSelect}
        disabled={primary.disabled}
        className={back ? undefined : "w-full"}
      >
        {primary.label}
      </Button>
    ));
  const beside = !!back && !!primary && !!badges;
  const shown = useProjectSwitch();
  return (
    <>
      <Head title={title} />
      {/* the title comes first: where the text is too large for one line, the controls go below it */}
      <header className="sticky top-0 z-20 flex min-h-14 flex-wrap items-center gap-x-1 border-b bg-canvas/95 pr-2 pl-4 backdrop-blur-sm">
        {back ? (
          <>
            <ButtonLink href={back.href} look="ghost" label={back.label} icon={<ChevronLeft className="size-5!" />} className="-ml-3" />
            <p className="min-w-0 flex-1 truncate font-medium">{subtitle ?? back.label}</p>
          </>
        ) : (
          <div className="min-w-20 flex-1">
            {/* a long title on the narrowest phones takes two lines rather than losing its end */}
            <h1 title={title} className="line-clamp-2 text-lg leading-tight font-semibold break-keep">{title}</h1>
          </div>
        )}
        <div className="ml-auto flex min-w-0 items-center gap-1">
          {!back && shown && shown.choices.length > 1 && (
            <Choices
              label={t("ui.switchProject")}
              trigger={
                <button
                  type="button"
                  aria-label={`${t("ui.switchProject")}: ${shown.name}`}
                  className="flex h-11 min-w-0 max-w-[min(7rem,40vw)] min-[360px]:max-w-[min(10rem,40vw)] items-center gap-1 rounded-md px-2 text-muted"
                >
                  <span className="truncate">{shown.name}</span>
                  <ChevronDown aria-hidden="true" className="size-4 shrink-0" />
                </button>
              }
              choices={shown.choices}
            />
          )}
          <Finder />
          <Menu actions={actions} narrow />
        </div>
      </header>
      <main id={MAIN_ID} tabIndex={-1} className="space-y-5 px-4 pt-4 pb-28 max-[11.25em]:pb-4 outline-none">
        {(back || badges || (!back && subtitle)) && (
          <div className="space-y-2">
            {back && (
              // two lines on a phone, so that the content of the record starts on the first screen
              <Title key={title} lines={2} className="text-xl font-semibold">
                {title}
              </Title>
            )}
            {!back && subtitle && <p className="text-muted">{subtitle}</p>}
            {(badges || beside) && (
              // the main action of a record stands on the line of its state, which it changes, not on a line of its own
              <div className="flex flex-wrap items-center gap-2">
                {badges}
                {beside && <span className="ml-auto">{button}</span>}
              </div>
            )}
          </div>
        )}
        {/* what the page is for is read before the page, as on the other devices */}
        {description && <p className="text-sm text-muted">{description}</p>}
        {!beside && button}
        <PageRefusal />
        {tabs && <div className="-mx-4 [&>nav]:px-4">{tabs}</div>}
        {children}
      </main>
    </>
  );
}

function FilterSheet({
  path,
  filters: shownByPage,
  narrowed,
  onClose,
  onApply,
  onReset,
}: {
  path: string;
  filters: Filter[];
  narrowed: boolean;
  onClose: () => void;
  onApply: (changed: Query) => void;
  onReset: () => void;
}) {
  // opened while a filter is on its way, the fields start from what was asked for, not from the page that is still shown
  const [asked] = useState(() => askedFor(path));
  const filters = shownByPage.map((filter) => withAsked(filter, asked));
  const [values, setValues] = useState<Query>({});
  const id = useId();
  const dates = filters.find((filter): filter is Extract<Filter, { type: "dates" }> => filter.type === "dates");
  const range = useDates(dates ?? { type: "dates", name: "dates", label: "", field: null, from: null, to: null });
  const set = (name: string, value: string | boolean | string[]) =>
    setValues((before) => ({ ...before, [name]: value === true ? "true" : value === false ? null : value }));
  const several = (filter: Extract<Filter, { type: "select" }>, control: object) => {
    const picked = values[filter.name];
    const shown = { ...filter, value: Array.isArray(picked) ? picked : chosenOf(filter.value) };
    const told = shown.value.length > 0 ? valueText(shown) : (filter.options.find((option) => option.value === "")?.label ?? "");
    return (
      <MultiSelect
        label={filter.label}
        options={filter.options}
        value={shown.value}
        onChange={(value) => set(filter.name, value)}
        trigger={
          <Button {...control} aria-label={`${filter.label}: ${told}`} className="w-full justify-between! font-normal">
            <span className="min-w-0 truncate">{told}</span>
            <ChevronDown aria-hidden="true" className="size-4 shrink-0 text-muted" />
          </Button>
        }
      />
    );
  };
  return (
    <Dialog open onClose={onClose} title={t("ui.filters")}>
      <form
        id={id}
        className="grid grid-cols-2 items-start gap-x-3 gap-y-5"
        onKeyDown={holdComposingEnter}
        onSubmit={(event) => {
          event.preventDefault();
          onApply({ ...values, ...(range.touched ? range.values : {}) });
        }}
      >
        {filters.map((filter) => {
          if (filter.type === "dates")
            return (
              <div key="dates" className="col-span-2 grid gap-5">
                {range.fields}
              </div>
            );
          if (filter.type === "check")
            return (
              <Choice
                key={filter.name}
                label={filter.label}
                defaultChecked={filter.value}
                onChange={(event) => set(filter.name, event.target.checked)}
              />
            );
          return (
            <Field key={filter.name} label={filter.label}>
              {(control) =>
                filter.type === "select" && filter.multiple ? (
                  several(filter, control)
                ) : filter.type === "select" ? (
                  <Select
                    {...control}
                    options={filter.options}
                    defaultValue={chosenOf(filter.value)[0] ?? ""}
                    onChange={(event) => set(filter.name, event.target.value)}
                  />
                ) : (
                  <Input
                    {...control}
                    defaultValue={filter.value ?? ""}
                    placeholder={filter.placeholder}
                    onChange={(event) => set(filter.name, event.target.value)}
                  />
                )
              }
            </Field>
          );
        })}
        {/* the buttons stay at the bottom of a sheet longer than the screen, as in the forms of the other popups */}
        <DialogFooter>
          <Button type="submit" form={id} look="primary" className="flex-1">
            {t("ui.apply")}
          </Button>
          {(narrowed || filters.some(isActive)) && <Button onClick={onReset}>{t("common.resetFilters")}</Button>}
        </DialogFooter>
      </form>
    </Dialog>
  );
}

function Filters(props: FiltersProps) {
  const [sheet, setSheet] = useState(false);
  const { open, active, narrowed, reset } = useFilters(props);
  const { search, filters } = props;
  return (
    <div className="space-y-2">
      {/* a filter of its own that does not fit beside the search goes to the next line, not past the screen */}
      <div className="flex flex-wrap gap-2">
        {search && (
          <SearchBox
            label={search.label}
            value={search.value}
            onSearch={(text) => open({ [search.name]: text })}
            className="min-w-32 flex-1"
          />
        )}
        {filters.length > 0 && (
          <Button
            icon={<SlidersHorizontal />}
            onClick={() => setSheet(true)}
            aria-haspopup="dialog"
            className={search ? undefined : "flex-1"}
          >
            {t("ui.filters")}
            {active.length > 0 && <span className="rounded-full bg-accent px-1.5 text-xs text-surface">{active.length}</span>}
          </Button>
        )}
        {props.children}
      </div>
      {narrowed && (
        <div className="flex items-center gap-2 text-sm">
          <p className="min-w-0 flex-1 truncate text-muted">
            {active.map((filter) => [filter.label, valueText(filter)].filter(Boolean).join(": ")).join(" · ")}
          </p>
          <button type="button" onClick={reset} className="min-h-11 shrink-0 px-1 font-medium text-accent">
            {t("common.resetFilters")}
          </button>
        </div>
      )}
      {sheet && (
        <FilterSheet
          path={props.path}
          filters={filters}
          narrowed={narrowed}
          onClose={() => setSheet(false)}
          onApply={(changed) => {
            setSheet(false);
            open(changed);
          }}
          onReset={() => {
            setSheet(false);
            reset();
          }}
        />
      )}
    </div>
  );
}

/**
 * One line for its number, one for what it is, one for its state and facts: a row stays within 88px, so a screen shows several. A row
 * that opens its record cuts what does not fit, since the record shows all of it; one that opens nothing shows it whole.
 */
function Records<T>(props: RecordsProps<T>) {
  const { label, rowKey, href, onOpen, item, actions, selection, empty } = props;
  const { shown: rows, more } = useRows(props);
  if (rows.length === 0) return empty;
  return (
    <>
      <ul aria-label={label} className="-mx-4 border-y bg-surface">
        {rows.map((row) => {
          const key = rowKey(row);
          const address = href?.(row);
          const { title, subtitle, status, facts = [] } = item(row);
          const menu = actions?.(row).some(Boolean) ? <Menu actions={actions(row)} /> : null;
          const shown = facts.filter((fact) => fact !== null && fact !== undefined && fact !== false && fact !== "");
          const body = (
            <>
              {subtitle && <span className="block truncate font-mono text-xs text-muted">{subtitle}</span>}
              {/* a title that opens nothing is read here and nowhere else, so none of it is cut */}
              <span className={cx("font-medium wrap-anywhere", address ? "line-clamp-2" : "block overflow-hidden")}>{title}</span>
              {(status || shown.length > 0) && (
                // no fact is cut: a short one goes to the next line whole, one longer than the line wraps
                <span className="mt-0.5 flex flex-wrap items-center gap-x-3 gap-y-0.5 text-sm text-muted">
                  {status && <span className="max-w-full break-words text-ink">{status}</span>}
                  {shown.map((fact, index) => (
                    <span key={index} className="max-w-full break-words">
                      {fact}
                    </span>
                  ))}
                </span>
              )}
            </>
          );
          return (
            <li key={key} className="flex items-center border-b last:border-b-0">
              {selection && (selection.can?.(row) ?? true) && (
                <label className="grid size-11 shrink-0 place-content-center pl-2">
                  <input
                    type="checkbox"
                    aria-label={selection.name(row)}
                    checked={selection.selected.has(key)}
                    onChange={() => selection.toggle(key)}
                    className="size-5 accent-accent"
                  />
                </label>
              )}
              {address ? (
                <Link
                  href={address}
                  className={cx("flex min-w-0 flex-1 items-center gap-2 py-2.5 pl-4 -outline-offset-2", menu ? "pr-1" : "pr-3")}
                >
                  <span className="min-w-0 flex-1">{body}</span>
                  {!menu && <ChevronRight aria-hidden="true" className="size-4 shrink-0 text-muted" />}
                </Link>
              ) : onOpen ? (
                <button
                  type="button"
                  aria-haspopup="dialog"
                  onClick={() => onOpen(row)}
                  className={cx("flex min-w-0 flex-1 items-center gap-2 py-2.5 pl-4 text-left -outline-offset-2", menu ? "pr-1" : "pr-3")}
                >
                  <span className="min-w-0 flex-1">{body}</span>
                  {!menu && <ChevronRight aria-hidden="true" className="size-4 shrink-0 text-muted" />}
                </button>
              ) : (
                <div className="min-w-0 flex-1 py-3 pr-1 pl-4">{body}</div>
              )}
              {menu && <span className="shrink-0 pr-2">{menu}</span>}
            </li>
          );
        })}
      </ul>
      {more}
    </>
  );
}

export const kit: Kit = { device: "phone", touch: true, sheet: true, Shell, Page, Filters, Records, Pager, Detail };
