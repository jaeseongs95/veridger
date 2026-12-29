// SPDX-License-Identifier: AGPL-3.0-or-later
import { Attention } from "../parts/overview/attention";
import { OverviewFrame } from "../parts/overview/frame";
import { ActiveMilestones } from "../parts/overview/milestones";

export default function Overview() {
  return (
    <OverviewFrame>
      <div className="space-y-6">
        {/* a phone keeps the milestones short, so that what needs attention is on the first screen */}
        <ActiveMilestones compact />
        <Attention />
      </div>
    </OverviewFrame>
  );
}
