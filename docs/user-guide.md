# User guide

[한국어](user-guide.ko.md) · [Documentation index](guide.md)

Use the admin console to organize project records and inspect their progress, evidence, and history.

## Projects and milestones

1. In **Projects**, create a project with a stable ID, a record ID prefix, and a display name. Use **Edit** to change the display name and description.
2. Open **Milestones** from the navigation bar or project shortcuts. Add the milestone you want to track, then open it.
3. The page of the milestone shows what is left before it can be closed. In its tabs, create issues, tasks and specifications, link existing ones, or unlink them. Unlinking an item removes its association with that milestone and keeps the item in the ledger. Moving a specification or task to another project also removes its milestone links in the project it leaves; **History** shows one unlink entry for each of those milestones.
4. Open **Overview** for the project and milestone. Use the active milestone readiness cards and action queue to find records that need a decision or follow-up.

## Record work and evidence

| Record | What to capture |
|---|---|
| Specification | The expected outcome, rationale, and acceptance criteria. Link the work and issues that affect it. |
| Issue | The observed problem or deviation, its symptoms, and the cause when established. Add observations, evidence, and related work as they become available. |
| Task | A unit of work with an owner, purpose, and success condition. Record its deliverable and report completion. |

A record opens with its text. Its deliverables, linked items and changes are in the tabs, and the buttons below its title open its verifications, tests, milestones and details. In **Milestones**, close a shipped milestone (`CLOSED`) or archive a canceled milestone (`ARCHIVED`), and restore it to `ACTIVE` when needed.

## Find records and trace changes

- Select a project and, where available, a milestone. Add the status, owner, or date filters that fit the question. The lists show both the number of matches and the number of rows on the current page.
- Press `Ctrl+K` or `/` on any page to find a page or a record by its name or number. The lists of issues, specifications and tasks are searched by title or ID, and the filters that are seldom needed are under **More filters**.
- Click a date heading to change its sort order. Date ranges use the browser's time zone and the lists show local times.
- Use **History** to find changes by entity, author, operation, and date. Without a start date it shows the last 7 days up to the end date (or now); the history of a single record is shown in full. Its milestone column shows the milestones the record had when the entry was written, by the names they had then.
- Use **Deliverables** to review what was delivered across projects: filter by target, kind, check result, attached evidence and date, open the evidence of a row, or open one deliverable to see its card, its files and a link to its issue, specification or task.

For a complete example from planning to independent review, see the [practical workflows](workflows.md). For sign-in or permission management, see the [administrator guide](administration.md).
