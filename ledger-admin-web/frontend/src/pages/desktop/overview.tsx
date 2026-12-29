// SPDX-License-Identifier: AGPL-3.0-or-later
import { Attention } from "../parts/overview/attention";
import { OverviewFrame } from "../parts/overview/frame";
import { ActiveMilestones } from "../parts/overview/milestones";
import { StatusCounts } from "../parts/overview/status";

export default function Overview() {
  return (
    <OverviewFrame>
      <div className="grid items-start gap-8 xl:grid-cols-[minmax(0,1fr)_360px]">
        <div className="min-w-0 space-y-8">
          <ActiveMilestones className="grid-cols-2 2xl:grid-cols-3" />
          <Attention />
        </div>
        <StatusCounts />
      </div>
    </OverviewFrame>
  );
}
