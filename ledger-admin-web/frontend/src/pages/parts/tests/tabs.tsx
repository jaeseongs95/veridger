// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { href } from "@/lib/links";
import { Tabs } from "@/ui/layout";

/** The pages of the tests: the cases, how far they check the records, and the purposes. */
export function TestTabs({ current, project }: { current: "tests" | "coverage" | "purposes"; project: string | null }) {
  const tabs = (["tests", "coverage", "purposes"] as const).map((name) => ({ label: t(`nav.${name}`), href: href(`/${name}`, { project }), current: name === current }));
  return <Tabs label={t("tests.sections")} tabs={tabs} />;
}
