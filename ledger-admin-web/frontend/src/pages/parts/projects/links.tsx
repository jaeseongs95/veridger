// SPDX-License-Identifier: AGPL-3.0-or-later
import { t } from "@/lib/i18n";
import { href } from "@/lib/links";
import { ButtonLink } from "@/ui/button";
import { Dialog } from "@/ui/dialog";
import type { Project } from "./types";

/** The pages of one project. */
export function QuickLinks({ project, onClose }: { project: Project | null; onClose: () => void }) {
  if (!project) return null;
  const id = encodeURIComponent(project.id);
  const of = (path: string) => href(path, { project: project.id });
  const links: [string, string][] = [
    ["nav.overview", of("/")],
    ["nav.issues", of("/issues")],
    ["nav.milestones", of("/milestones")],
    ["nav.specs", of("/specs")],
    ["nav.adrs", of("/adrs")],
    ["nav.tasks", of("/tasks")],
    ...(project.testsEnabled ? [["projects.quick.tests", of("/tests")] as [string, string]] : []),
    ["nav.verifications", of("/verifications")],
    ["nav.projectCi", `/projects/${id}/ci`],
    ["nav.history", of("/history")],
  ];
  return (
    <Dialog open onClose={onClose} title={t("projects.open")} description={`${project.displayName} · ${project.id}`}>
      <nav aria-label={t("projects.open")} className="grid grid-cols-2 gap-2">
        {links.map(([key, address]) => (
          <ButtonLink key={key} href={address}>
            {t(key)}
          </ButtonLink>
        ))}
      </nav>
    </Dialog>
  );
}
