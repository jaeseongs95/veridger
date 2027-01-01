// SPDX-License-Identifier: AGPL-3.0-or-later
// What the shells of all devices need: the menu, the account, the project and the messages after a saved form.
// the icon of the console: the server serves the same file as the icon of its pages
import mark from "../../../src/main/resources/static/favicon.svg";
import { router, usePage } from "@inertiajs/react";
import { CircleCheck, Monitor, Moon, Smartphone, Sun, SunMoon, Tablet, TriangleAlert, X } from "lucide-react";
import { useEffect, useState } from "react";
import { useProps } from "@/lib/app";
import { locale, t } from "@/lib/i18n";
import { href } from "@/lib/links";
import { postOnce } from "@/lib/requests";
import { type Theme, setTheme, useTheme } from "@/lib/theme";
import type { Device, Flash as FlashProps } from "@/lib/types";
import { Button } from "@/ui/button";
import { cx } from "@/ui/cx";
import type { Action } from "@/ui/menu";
import { currentItem, navGroups, type PageProjects, projectOf, rememberedProject } from "./nav";

export function useNav() {
  const props = useProps() as PageProjects;
  const { app } = props;
  const { url } = usePage();
  const groups = navGroups(app);
  return { app, groups, current: currentItem(groups, url), project: rememberedProject(projectOf(props)) };
}

/** The project that the page shows, and the others it can show; a page of one record has a name and no choices. */
export function useProjectSwitch(): { name: string; choices: Action[] } | null {
  const props = useProps() as PageProjects & { project?: { id: string }; projectId?: string };
  const { app, choice, overview, filter, allProjectsToken = "" } = props;
  const { url } = usePage();
  const { current } = useNav();
  if (!current) return null;
  const nameOf = (id: string) => app.projects[id] ?? id;
  if (!current.project) {
    // the pages of one project below the list of projects, such as its rules and its CI, name it where the switch stands
    const one = current.key === "projects" ? (props.project?.id ?? props.projectId) : undefined;
    return one ? { name: nameOf(one), choices: [] } : null;
  }
  const list = url.split(/[?#]/, 1)[0] === current.path;
  const selected = list && current.anyProject && !overview ? (filter?.project ?? null) : projectOf(props);
  if (!list) return selected ? { name: nameOf(selected), choices: [] } : null;
  const projects = (overview ?? choice)?.projects.filter((one) => one.active || one.id === selected) ?? [];
  const choices = projects.map((one) => ({
    label: one.active ? one.displayName : `${one.displayName} (${t("projects.inactive")})`,
    checked: one.id === selected,
    onSelect: () => openProject(url, one.id),
  }));
  if (current.anyProject) choices.unshift({ label: t("common.allProjects"), checked: !selected, onSelect: () => openProject(url, allProjectsToken) });
  if (projects.length === 0) return null;
  return { name: choices.find((one) => one.checked)?.label ?? (selected ? nameOf(selected) : t("common.allProjects")), choices };
}

/** Opens the present list for another project; its filters are of the old project, so they go. */
export function openProject(url: string, project: string): void {
  router.get(href(url.split(/[?#]/, 1)[0] ?? "/", { project }));
}

const THEMES: { theme: Theme; icon: typeof Sun }[] = [
  { theme: "system", icon: SunMoon },
  { theme: "light", icon: Sun },
  { theme: "dark", icon: Moon },
];
const DEVICES: { device: Device; icon: typeof Sun }[] = [
  { device: "phone", icon: Smartphone },
  { device: "tablet", icon: Tablet },
  { device: "desktop", icon: Monitor },
];

/** The settings of the person at the browser: the theme and the kind of device the pages are made for. */
export function useSettings(): { themes: Action[]; devices: Action[]; /** The user guide of this version. */ help: string; signOut: () => void } {
  const theme = useTheme();
  const { app } = useProps();
  const { url } = usePage();
  const setDevice = (mode: Device | "auto") => postOnce("/ui/view-mode", { mode, returnTo: url }, { onSuccess: () => location.reload() });
  return {
    themes: THEMES.map((one) => ({ label: t(`theme.${one.theme}`), icon: <one.icon />, checked: theme === one.theme, onSelect: () => setTheme(one.theme) })),
    devices: [
      { label: t("viewMode.auto"), checked: !app.deviceChosen, onSelect: () => setDevice("auto") },
      ...DEVICES.map((one) => ({
        label: t(`viewMode.${one.device}`),
        icon: <one.icon />,
        checked: app.deviceChosen && app.device === one.device,
        onSelect: () => setDevice(one.device),
      })),
    ],
    help: `https://github.com/jaeseongs95/veridger/blob/v${app.version}/docs/user-guide${locale() === "ko" ? ".ko" : ""}.md`,
    signOut: () => postOnce("/logout"),
  };
}

/** What a saved form says on the next page. It goes by itself; a warning stays until it is closed. */
export function Flash({ className }: { className: string }) {
  const page = usePage();
  const props = page.props as unknown as FlashProps;
  const [closed, setClosed] = useState<unknown>(null);
  const warning = props.flashWarningKey;
  const key = warning ?? props.flashKey;
  useEffect(() => {
    if (!key || warning) return undefined;
    const timer = setTimeout(() => setClosed(page), 6000);
    return () => clearTimeout(timer);
  }, [key, warning, page]);
  const args = (warning ? props.flashWarningArgs : props.flashArgs) ?? [];
  const open = key && closed !== page;
  return (
    <output className={cx("block", className)}>
      {open && (
        <span className="flex items-start gap-3 rounded-md bg-surface py-2 pr-2 pl-4 shadow-pop">
          {warning ? <TriangleAlert aria-hidden="true" className="mt-1.5 size-4 shrink-0 text-warn" /> : <CircleCheck aria-hidden="true" className="mt-1.5 size-4 shrink-0 text-good" />}
          <span className="min-w-0 flex-1 py-1 whitespace-pre-line">
            {props.flashKey && t(props.flashKey, ...(props.flashArgs ?? []))}
            {warning && `${props.flashKey ? "\n" : ""}${t(warning, ...args)}`}
          </span>
          <Button look="ghost" label={t("common.close")} icon={<X />} onClick={() => setClosed(page)} />
        </span>
      )}
    </output>
  );
}

/** The id of the main area of every page, which the skip link goes to. */
export const MAIN_ID = "main";

export const SkipLink = () => (
  // not-sr-only takes the padding away, so the padding and the height are those of the focused link
  <a
    href={`#${MAIN_ID}`}
    className="sr-only z-50 rounded-md bg-surface shadow-pop focus:not-sr-only focus:fixed focus:top-2 focus:left-2 focus:flex focus:min-h-11 focus:items-center focus:px-4 focus:py-2"
  >
    {t("nav.skip")}
  </a>
);

/** The mark of the product. */
export const Logo = ({ className }: { className?: string }) => <img src={mark} alt="" className={className} />;
