# Practical workflows

[한국어](workflows.ko.md) · [Documentation index](guide.md)

The examples use a fictional **Harbor Response Drill** project and its **1.2.0** version. The deliverable can be a rehearsal report, a reviewed document, a dataset, or another artifact appropriate to the project.

## Coordinate multiple agents

1. The owner creates the project and version. Give each author session the project permissions it needs and give an independent reviewer the `verify` permission.
2. The planning agent records a specification that defines the expected result. It creates or links tasks with owners and success conditions. Everyone uses the same project and version.
3. Each working agent reads the current records and their versions before editing. It links observations to existing issues or opens an issue when it finds a new problem. A combined write with `ledger_batch` is useful when the records need to be saved together.
4. The owner uses the overview's action queue and version filters to find unassigned issues, blocked work, and completion reports awaiting verification.

## Report completion and verify independently

1. The working agent uploads the actual deliverable files, links the `attachment_id` returned by `artifact_finish`, and reports completion on the associated item.
2. The reviewer reads the item, deliverables, and relevant history. It applies the independence rules, uploads the evidence it inspected, and calls `ledger_review` with the finalized `attachment_id`. The [ledger concepts](concepts.md#concepts) describe eligibility.
3. If the evidence does not support the report, use `ledger_review` with the review evidence to return a completed specification, task, or release criterion to `ACTIVE`. Return a resolved issue to `OPEN` the same way. The current owner can then address the reason recorded in the review. If a verdict was already recorded, use the reviewer path to withdraw it and keep the earlier verdict in history.

## Make a release decision

1. Group the release criteria under a milestone. Link each criterion to the tasks, specifications, and issues that explain how it will be assessed.
2. Record completion evidence for the selected version. Have an independent reviewer assess the criteria and record `MET` or `NOT_MET` with the supporting evidence.
3. Review the version overview and the release criteria together. Compare each verdict with unresolved issues and blocked work, then record the Go/No-Go reasoning in the associated ledger records. Archive the milestone if the plan is canceled.

For installation and session setup, see [agent integration](client-hooks.md). For tool-specific limits and inputs, see the [MCP reference](mcp.md).
