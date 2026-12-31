#!/usr/bin/env bash
# Names the milestone of the ledger that takes the results of this run: the repository variable VERIDGER_MILESTONE
# (MILESTONE_OVERRIDE), else the version of gradle.properties. A milestone whose tag stands on another commit is released, and the
# results of later work do not belong to it, so the run stops there. The name goes to the outputs of the step and to the summary
# of the run. The checkout holds the tags.
set -euo pipefail

milestone="${MILESTONE_OVERRIDE:-}"
named_by="the repository variable VERIDGER_MILESTONE"
if [[ -z "$milestone" ]]; then
  milestone="$(sed -n 's/^version=//p' gradle.properties | tr -d '\r')"
  named_by="the version of gradle.properties"
fi

released="$(git rev-parse --verify --quiet "refs/tags/v$milestone^{commit}" || true)"
if [[ -n "$released" && "$released" != "$(git rev-parse HEAD)" ]]; then
  refusal="The milestone $milestone, named by $named_by, is released already (tag v$milestone). Set the repository variable VERIDGER_MILESTONE to the milestone in work."
  echo "::error::$refusal"
  echo "$refusal" >> "$GITHUB_STEP_SUMMARY"
  exit 1
fi

echo "name=$milestone" >> "$GITHUB_OUTPUT"
echo "The results of this run go to the milestone $milestone of the ledger, named by $named_by." >> "$GITHUB_STEP_SUMMARY"
