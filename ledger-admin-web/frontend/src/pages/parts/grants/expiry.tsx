// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { Button } from "@/ui/button";
import { Field, Input } from "@/ui/field";
import { daysFromNow } from "./model";

const QUICK = [
  { days: 7, key: "grants.expiry.7d" },
  { days: 30, key: "grants.expiry.30d" },
  { days: 90, key: "grants.expiry.90d" },
  { days: 0, key: "grants.expiry.never" },
];

export function ExpiryField({ value, onChange, error }: { value: string; onChange: (value: string) => void; error?: string }) {
  return (
    <div className="grid content-start gap-2">
      <Field label={t("grants.expires.short")} error={error}>
        {(control) => <Input {...control} name="expiresAt" spellCheck={false} value={value} onChange={(event) => onChange(event.target.value)} />}
      </Field>
      <div className="flex flex-wrap gap-2">
        {QUICK.map((quick) => (
          <Button key={quick.key} onClick={() => onChange(quick.days ? daysFromNow(quick.days) : "")}>
            {t(quick.key)}
          </Button>
        ))}
      </div>
    </div>
  );
}
