// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { ButtonLink } from "@/ui/button";
import { Empty } from "@/ui/layout";

export const TestsDisabled = () => (
  <Empty title={t("tests.disabled.title")} action={<ButtonLink href="/projects">{t("tests.disabled.enableLink")}</ButtonLink>}>
    {t("tests.disabled.body")}
  </Empty>
);
