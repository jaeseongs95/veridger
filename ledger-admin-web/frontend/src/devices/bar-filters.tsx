// SPDX-License-Identifier: AGPL-3.0-or-later
// The filters of a tablet and a desktop: one row above the list, and a choice is applied at once.
import { Popover } from "@base-ui/react/popover";
import { ChevronDown, SlidersHorizontal } from "lucide-react";
import { useRef, useState } from "react";
import { askedFor, sameChoices, useAsked } from "@/lib/asked";
import { t } from "@/lib/i18n";
import type { Query } from "@/lib/links";
import { SearchBox } from "@/records/controls";
import { useDates } from "@/records/dates";
import { chosenOf, isActive, useFilters, valueText, withAsked } from "@/records/filters";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import { MultiSelect } from "@/ui/multi-select";
import { type Filter, type FiltersProps, useKit } from "./kit";

function usePill(active: boolean): string {
  const { touch } = useKit();
  return cx(
    "relative inline-flex min-w-0 max-w-[min(15rem,100%)] items-center gap-1.5 rounded-md border px-2.5",
    touch ? "min-h-11 text-base" : "min-h-8 text-sm",
    active ? "border-accent bg-accent-soft text-accent" : "border-control bg-surface hover:bg-hover",
  );
}

type SelectFilter = Extract<Filter, { type: "select" }>;

/**
 * A choice of several values. A press is shown at once and the list of choices stays open for the next one; what was chosen is
 * asked for once, when the list closes. `atOnce` is for a list that the browser narrows itself: each press is applied.
 */
function MultiPill({ filter, open, atOnce }: { filter: SelectFilter; open: (changed: Query) => void; atOnce?: boolean }) {
  useAsked();
  const asked = atOnce ? undefined : askedFor(window.location.pathname)?.getAll(filter.name);
  // a filter that always has a value gets it from the server when the address does not name one
  const given = asked && (asked.length > 0 || !filter.required) ? asked : chosenOf(filter.value);
  // what was pressed since the list was opened
  const [ticked, setTicked] = useState<string[] | null>(null);
  // the list can close in the same press that chooses, before the component is drawn again
  const pressed = useRef<string[] | null>(null);
  const picked = ticked ?? given;
  const shown = { ...filter, value: picked };
  const choose = (value: string[]) => {
    if (atOnce) return open({ [filter.name]: value });
    pressed.current = value;
    setTicked(value);
  };
  const toggled = (opened: boolean) => {
    const value = pressed.current;
    if (opened || !value) return;
    pressed.current = null;
    setTicked(null);
    if (!sameChoices(value, given)) open({ [filter.name]: value });
  };
  return (
    <MultiSelect
      label={filter.label}
      options={filter.options}
      value={picked}
      onChange={choose}
      onOpenChange={toggled}
      trigger={
        <button type="button" className={usePill(isActive(shown))}>
          <span className={cx("min-w-0 truncate", (isActive(shown) || filter.required) && "font-medium")}>
            {picked.length > 0 ? `${filter.label}: ${valueText(shown)}` : filter.label}
          </span>
          <ChevronDown aria-hidden="true" className="size-4 shrink-0 opacity-60" />
        </button>
      }
    />
  );
}

/** A choice that narrows a list; `open` gets the parameter it changes. */
export function SelectPill({ filter, open, atOnce }: { filter: SelectFilter; open: (changed: Query) => void; atOnce?: boolean }) {
  return filter.multiple ? <MultiPill filter={filter} open={open} atOnce={atOnce} /> : <SinglePill filter={filter} open={open} />;
}

function SinglePill({ filter, open }: { filter: SelectFilter; open: (changed: Query) => void }) {
  return (
    <span
      className={cx(usePill(isActive(filter)), "pr-7 focus-within:outline-2 focus-within:outline-offset-2 focus-within:outline-accent")}
    >
      {/* the name stays beside the value: a value alone does not say what it narrows */}
      {/* the select over it takes the press, so what it shows is read here and none of it is cut */}
      <span aria-hidden="true" className={cx("min-w-0 break-words", (isActive(filter) || filter.required) && "font-medium")}>
        {filter.value ? (
          <>
            <span>{filter.label}: </span>
            <span>{valueText(filter)}</span>
          </>
        ) : (
          filter.label
        )}
      </span>
      <ChevronDown aria-hidden="true" className="absolute right-2 size-4 opacity-60" />
      <select
        aria-label={filter.label}
        value={chosenOf(filter.value)[0] ?? ""}
        onChange={(event) => open({ [filter.name]: event.target.value })}
        className="absolute -top-px -left-px h-[calc(100%+2px)] w-[calc(100%+2px)] opacity-0 outline-none"
      >
        {filter.options.map((option) => (
          <option key={option.value} value={option.value}>
            {option.label}
          </option>
        ))}
      </select>
    </span>
  );
}

type DatesFilter = Extract<Filter, { type: "dates" }>;

/** The fields of the popover. They are made anew at each opening, from what was asked for last while that is on its way. */
function DatesForm({ filter, apply }: { filter: DatesFilter; apply: (changed: Query) => void }) {
  const [start] = useState(() => withAsked(filter, askedFor(window.location.pathname)) as DatesFilter);
  // a recent range applies at once, as the other filters do; two dates of one's own wait for "apply"
  const { fields, values, touched } = useDates(start, apply);
  return (
    <>
      {fields}
      <div className="flex gap-2">
        <Button look="primary" onClick={() => apply(touched ? values : {})}>
          {t("ui.apply")}
        </Button>
        {isActive(start) && (
          <Button look="ghost" onClick={() => apply({ dateField: null, dateFrom: null, dateTo: null, dateZone: null })}>
            {t("ui.clear")}
          </Button>
        )}
      </div>
    </>
  );
}

function DatesPill({ filter, open }: { filter: DatesFilter; open: (changed: Query) => void }) {
  const [shown, setShown] = useState(false);
  const apply = (changed: Query) => {
    setShown(false);
    open(changed);
  };
  return (
    <Popover.Root open={shown} onOpenChange={setShown}>
      <Popover.Trigger className={usePill(isActive(filter))}>
        <span className="truncate">{isActive(filter) ? valueText(filter) : filter.label}</span>
        <ChevronDown aria-hidden="true" className="size-4 shrink-0 opacity-60" />
      </Popover.Trigger>
      <Popover.Portal>
        <Popover.Positioner positionMethod="fixed" sideOffset={6} align="start" collisionPadding={12} className="z-50">
          <Popover.Popup aria-label={filter.label} className="grid w-72 gap-4 rounded-lg bg-surface p-4 shadow-pop outline-none">
            <DatesForm filter={filter} apply={apply} />
          </Popover.Popup>
        </Popover.Positioner>
      </Popover.Portal>
    </Popover.Root>
  );
}

function CheckPill({ filter, open }: { filter: Extract<Filter, { type: "check" }>; open: (changed: Query) => void }) {
  return (
    <button
      type="button"
      aria-pressed={filter.value}
      className={usePill(filter.value)}
      onClick={() => open({ [filter.name]: filter.value ? null : "true" })}
    >
      {filter.label}
    </button>
  );
}

function OneFilter({ filter, open }: { filter: Filter; open: (changed: Query) => void }) {
  const { touch } = useKit();
  switch (filter.type) {
    case "select":
      return <SelectPill filter={filter} open={open} />;
    case "dates":
      return <DatesPill key={`${filter.from}${filter.to}`} filter={filter} open={open} />;
    case "check":
      return <CheckPill filter={filter} open={open} />;
    case "text":
      return (
        <SearchBox
          label={filter.label}
          example={filter.placeholder}
          value={filter.value}
          onSearch={(text) => open({ [filter.name]: text })}
          className={touch ? "w-[min(18rem,100%)]" : "w-[min(14rem,100%)]"}
        />
      );
  }
}

/** The filters that are seldom used. */
function MorePill({ filters, open }: { filters: Filter[]; open: (changed: Query) => void }) {
  const { touch } = useKit();
  return (
    <Popover.Root>
      <Popover.Trigger className={usePill(false)}>
        <SlidersHorizontal aria-hidden="true" className="size-4 opacity-60" />
        {t("ui.moreFilters")}
      </Popover.Trigger>
      <Popover.Portal>
        <Popover.Positioner positionMethod="fixed" sideOffset={6} align="start" collisionPadding={12} className="z-50">
          {/* one column of fields of one width, so that a text field and a choice line up and an example is not cut short */}
          <Popover.Popup
            aria-label={t("ui.moreFilters")}
            className={cx(
              touch ? "w-80" : "w-72",
              "flex max-w-[var(--available-width)] flex-col gap-3 rounded-lg bg-surface p-4 shadow-pop outline-none [&>*]:w-full! [&>*]:max-w-none!",
            )}
          >
            {filters.map((filter) => (
              <OneFilter key={filter.name} filter={filter} open={open} />
            ))}
          </Popover.Popup>
        </Popover.Positioner>
      </Popover.Portal>
    </Popover.Root>
  );
}

export function BarFilters(props: FiltersProps) {
  const { touch } = useKit();
  const { open, narrowed, reset } = useFilters(props);
  const behind = props.filters.filter((filter) => filter.more && !isActive(filter));
  return (
    <div className="flex flex-wrap items-center gap-2">
      {props.search && (
        <SearchBox
          label={props.search.label}
          value={props.search.value}
          onSearch={(text) => open({ [props.search!.name]: text })}
          className={touch ? "w-[min(18rem,100%)]" : "w-[min(12rem,100%)] xl:w-[min(16rem,100%)]"}
        />
      )}
      {props.filters.map((filter) => !behind.includes(filter) && <OneFilter key={filter.name} filter={filter} open={open} />)}
      {behind.length > 0 && <MorePill filters={behind} open={open} />}
      {props.children}
      {narrowed && (
        <Button look="ghost" onClick={reset} className="text-muted">
          {t("common.resetFilters")}
        </Button>
      )}
    </div>
  );
}
