// SPDX-License-Identifier: AGPL-3.0-or-later

// The script of the admin pages (a module: the content security policy allows scripts of the application itself only). It
// starts the shell and the SPA navigation once, and connects the features of each page in this order: the times, the
// passkeys, the grids (the features below find the rows in them), then the forms and dialogs of the page.

import { onElements, onPage, start } from "./page.js";
import { rememberPage } from "./parts.js";
import { scrollActiveNavIntoView, startShell } from "./shell.js";
import { startNavigation } from "./navigation.js";
import { connectLocalTimes } from "./local-time.js";
import { connectPasskeys } from "./passkey.js";
import { connectGrids } from "./grid.js";
import { connectMenus } from "./menu.js";
import { connectAutoOpen, connectModals, sendOnce } from "./modal.js";
import { connectChoiceText, connectCodePreviews, connectCommon } from "./common.js";
import { connectProjectAttributes } from "./project-attributes.js";
import { connectScopes } from "./scopes.js";
import { connectCodeEditor, connectCodeFilters, connectRefusedEdits } from "./codes.js";
import { connectGrantForms, connectGrantSessions } from "./grants.js";
import { connectConfirmAction, connectConfirmName } from "./confirm.js";
import { connectSearch } from "./list-search.js";
import { connectTagPicker } from "./tag-picker.js";
import { connectAttachments, connectCellDialogs, connectHistoryChanges } from "./history.js";
import {
  connectMilestoneEdit, connectMilestoneFilter, connectMilestoneLifecycle, connectMilestoneLink, connectMilestoneSelection,
  connectProjectReload, connectTabRow
} from "./milestones.js";
import { connectOAuth } from "./oauth.js";
import { connectListFilters } from "./list-filters.js";
import { connectStatusChange } from "./status-change.js";
import { connectUpdates } from "./updates.js";
import { connectAttention } from "./attention.js";
import { connectGuidelinesFile } from "./review-guidelines.js";
import { connectTabs } from "./tabs.js";

rememberPage();
startShell();

onPage(connectLocalTimes);
onPage(connectPasskeys);
onPage(scrollActiveNavIntoView);
// before the grids and the dialogs: a panel with a refused form is shown when they are laid out or opened
onElements("[data-tabs]", connectTabs);
onPage(connectGrids);
onPage(connectProjectAttributes);
onPage(connectCommon);
onElements("select[data-choice-text]", connectChoiceText);
onPage(connectMenus);
onPage(connectModals);
onElements("form[data-send-once]", (form, signal) => sendOnce(form, signal));
onPage(connectScopes);
onPage(connectCodeEditor);
onPage(connectRefusedEdits);
onPage(connectGrantForms);
onElements("form[data-confirm-form]", connectConfirmName);
onPage(connectAutoOpen);
onElements("[data-table-search]", connectSearch);
onElements("[data-tag-picker]", connectTagPicker);
onPage(connectGrantSessions);
onPage(connectCodeFilters);
onPage(connectAttachments);
onPage(connectHistoryChanges);
onPage(connectCellDialogs);
onPage(connectMilestoneLifecycle);
onPage(connectMilestoneEdit);
onElements("[data-milestone-list]", connectMilestoneSelection);
onElements("form[data-link-form]", connectMilestoneLink);
onElements("[data-tab-row]", connectTabRow);
onElements("select[data-milestone-source]", connectMilestoneFilter);
onElements("select[data-project-reload]", connectProjectReload);
onPage(connectOAuth);
onPage(connectListFilters);
onPage(connectStatusChange);
onPage(connectCodePreviews);
onPage(connectUpdates);
onPage(connectAttention);
onPage(connectConfirmAction);
onElements("[data-guidelines-file]", connectGuidelinesFile);

start();
startNavigation();
