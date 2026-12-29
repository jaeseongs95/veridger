// SPDX-License-Identifier: AGPL-3.0-or-later
import { Attention } from "../parts/overview/attention";
import { OverviewFrame } from "../parts/overview/frame";
import { ActiveMilestones } from "../parts/overview/milestones";
import { StatusCounts } from "../parts/overview/status";

export default function Overview() {
  return (
    <OverviewFrame>
      <div className="space-y-6">
        <ActiveMilestones />
        <Attention />
        <StatusCounts />
      </div>
    </OverviewFrame>
  );
}
