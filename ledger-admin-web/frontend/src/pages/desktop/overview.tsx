// SPDX-License-Identifier: AGPL-3.0-or-later
import { Attention } from "../parts/overview/attention";
import { OverviewFrame } from "../parts/overview/frame";
import { ActiveMilestones } from "../parts/overview/milestones";

export default function Overview() {
  return (
    <OverviewFrame>
      <div className="space-y-8">
        {/* the server sends at most six: two or three columns fill their rows */}
        <ActiveMilestones className="grid-cols-2 xl:grid-cols-3" />
        <Attention />
      </div>
    </OverviewFrame>
  );
}
