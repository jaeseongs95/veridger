// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import type { Filter } from "@/devices/kit";
import { timeZone } from "@/lib/format";
import { t } from "@/lib/i18n";
import type { Query } from "@/lib/links";
import { Button } from "@/ui/button";
import { Field, Input, Select } from "@/ui/field";

/** The ranges that are asked for most, a choice of one click instead of two dates. */
const RANGES = [7, 30, 90];

/** A day before today as the date fields write it, in the time zone of this browser. */
function daysAgo(days: number): string {
  const day = new Date();
  day.setDate(day.getDate() - days);
  return `${day.getFullYear()}-${String(day.getMonth() + 1).padStart(2, "0")}-${String(day.getDate()).padStart(2, "0")}`;
}

type Dates = Extract<Filter, { type: "dates" }>;

/** The fields of a range of dates; `values` is what they put into the address. A recent range is chosen at once with `pick`. */
export function useDates(filter: Dates, pick?: (values: Query) => void) {
  const [field, setField] = useState(filter.field ?? "created");
  const [from, setFrom] = useState(filter.from ?? "");
  const [to, setTo] = useState(filter.to ?? "");
  const values: Query = from || to ? { dateField: filter.single ? null : field, dateFrom: from, dateTo: to, dateZone: timeZone() } : { dateField: null, dateFrom: null, dateTo: null, dateZone: null };
  const recent = (days: number) => {
    const start = daysAgo(days - 1);
    setFrom(start);
    setTo("");
    pick?.({ dateField: filter.single ? null : field, dateFrom: start, dateTo: null, dateZone: timeZone() });
  };
  const fields = (
    <>
      <div className="flex flex-wrap gap-2">
        {RANGES.map((days) => (
          <Button key={days} aria-pressed={from === daysAgo(days - 1) && !to} onClick={() => recent(days)}>
            {t("dates.recent", days)}
          </Button>
        ))}
      </div>
      {!filter.single && (
        <Field label={t("dates.field")}>
          {(control) => (
            <Select
              {...control}
              value={field}
              onChange={(event) => setField(event.target.value)}
              options={[
                { value: "created", label: t("col.created") },
                { value: "updated", label: t("col.updated") },
              ]}
            />
          )}
        </Field>
      )}
      <Field label={t("dates.from")}>{(control) => <Input {...control} type="date" value={from} max={to || undefined} onChange={(event) => setFrom(event.target.value)} />}</Field>
      <Field label={t("dates.to")}>{(control) => <Input {...control} type="date" value={to} min={from || undefined} onChange={(event) => setTo(event.target.value)} />}</Field>
    </>
  );
  return { fields, values };
}
