// SPDX-License-Identifier: AGPL-3.0-or-later
import { useState } from "react";
import type { Filter } from "@/devices/kit";
import { timeZone } from "@/lib/format";
import { t } from "@/lib/i18n";
import type { Query } from "@/lib/links";
import { Field, Input, Select } from "@/ui/field";

type Dates = Extract<Filter, { type: "dates" }>;

/** The fields of a range of dates; `values` is what they put into the address. */
export function useDates(filter: Dates) {
  const [field, setField] = useState(filter.field ?? "created");
  const [from, setFrom] = useState(filter.from ?? "");
  const [to, setTo] = useState(filter.to ?? "");
  const values: Query = from || to ? { dateField: filter.single ? null : field, dateFrom: from, dateTo: to, dateZone: timeZone() } : { dateField: null, dateFrom: null, dateTo: null, dateZone: null };
  const fields = (
    <>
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
