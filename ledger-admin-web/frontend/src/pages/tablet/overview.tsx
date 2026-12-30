// SPDX-License-Identifier: AGPL-3.0-or-later
import { Attention } from "../parts/overview/attention";
import { OverviewFrame } from "../parts/overview/frame";
import { ActiveMilestones } from "../parts/overview/milestones";

export default function Overview() {
  return (
    <OverviewFrame>
      <div className="space-y-7">
        <ActiveMilestones className="grid-cols-2 lg:grid-cols-3" />
        <Attention />
      </div>
    </OverviewFrame>
  );
}
