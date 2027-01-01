// SPDX-License-Identifier: AGPL-3.0-or-later
import { Head } from "@inertiajs/react";
import type { ReactNode } from "react";
import { Logo, MAIN_ID } from "@/devices/shared";
import { useApp } from "@/lib/app";
import { t } from "@/lib/i18n";
import { NotChecked } from "@/ui/standing";

/** The page before the console: one card in the middle, without a menu. */
export function EntryCard({ title, children, wide }: { title: string; children: ReactNode; wide?: boolean }) {
  return (
    <div className={`mx-auto w-full space-y-6 rounded-lg border bg-surface p-6 sm:p-8 ${wide ? "max-w-180" : "max-w-100"}`}>
      <Head title={title} />
      <h1 className="text-xl font-semibold">{title}</h1>
      {children}
    </div>
  );
}

export function Entry({ children }: { children: ReactNode }) {
  const { sourceUrl, version } = useApp();
  return (
    <div className="flex min-h-dvh flex-col gap-6 px-4 py-8">
      <p className="mx-auto flex items-center gap-2.5 text-md font-semibold">
        <Logo className="size-7" />
        Veridger
      </p>
      <main id={MAIN_ID} className="grid flex-1 grid-cols-[minmax(0,1fr)] items-start wrap-anywhere sm:items-center">
        <div>
          <NotChecked />
          {children}
        </div>
      </main>
      <footer className="text-center text-xs text-muted">
        <a href={sourceUrl} rel="noopener noreferrer" className="inline-flex min-h-11 items-center underline-offset-3 hover:underline">
          {t("ui.source")}
        </a>{" "}
        · {t("ui.version", version)}
      </footer>
    </div>
  );
}
