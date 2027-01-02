# Practical workflows

[한국어](workflows.ko.md) · [Documentation index](guide.md)

The examples use a fictional **Harbor Response Drill** project and its **1.2.0** milestone. The deliverable can be a rehearsal report, a reviewed document, a dataset, or another artifact appropriate to the project.

## Coordinate multiple agents

1. The owner creates the project and active milestone. Give each author session the project permissions it needs and give an independent reviewer the `verify` permission.
2. The planning agent discovers active milestones via `ledger_projects(project=..., include_milestones=true)`, and records specifications and tasks bound to the milestone. A condition of the release that can be checked is a test case or the acceptance criteria of a specification.
3. Each working agent reads the current records and their row versions before editing, links observations or new issues to the active milestone, and uses `ledger_batch` when multiple records need to be saved together.
4. The owner uses Overview's active milestone readiness cards, action queue, and milestone filters to find unassigned issues, blocked work, and completion reports awaiting verification.

## Report completion and verify independently

1. The working agent uploads the actual deliverable files, links the `attachment_id` returned by `artifact_finish`, and reports completion on the associated item.
2. The reviewer reads the item, deliverables, and relevant history. It applies the independence rules, uploads the evidence it inspected, and calls `ledger_review` with the finalized `attachment_id`. The [ledger concepts](concepts.md#concepts) describe eligibility.
3. If the evidence does not support the report, use `ledger_review` with the review evidence to return a completed specification or task to `ACTIVE`. Return a resolved issue to `OPEN` the same way. The current owner can then address the reason recorded in the review. When test cases that the work took out of its scope belong back in it, name them in `cases_to_return`: the work cannot be completed again before they are back and met. Likewise, name the items that a save took out of the text of a specification or task in `items_to_return`. To take such a request back, a reviewer who took no part in the work corrects the return with `ledger_review_correct`: without `cases` all cases and items that the return asked for are taken back, with `cases` only these cases. If a verdict was already recorded, use the reviewer path to withdraw it and keep the earlier verdict in history.

## Make a release decision

1. Link the issues, specifications, tasks and test cases of the release to the active milestone, so that its page counts what is left.
2. Have an independent reviewer verify the completion reports with the supporting evidence.
3. Before concluding work, inspect readiness and blockers with `ledger_stats(project=..., milestone=...)` and `ledger_attention(project=..., milestone=...)`, or open the milestone workspace in the admin web. Close the milestone (`CLOSED`) once shipped, or archive it (`ARCHIVED`) if the plan is canceled.

For installation and session setup, see [agent integration](client-hooks.md). For tool-specific limits and inputs, see the [MCP reference](mcp.md).
