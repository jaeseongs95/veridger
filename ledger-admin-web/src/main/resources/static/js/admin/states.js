// SPDX-License-Identifier: AGPL-3.0-or-later

// The states and choices of the server that the scripts compare, by the names the server gives them.

/** The state of a common code (CodeState). */
export const CODE_STATE = Object.freeze({ ACTIVE: "ACTIVE", INACTIVE: "INACTIVE" });

/** The status of a milestone that a script treats in its own way (MilestoneStatus). */
export const MILESTONE_STATUS = Object.freeze({ ACTIVE: "ACTIVE", ARCHIVED: "ARCHIVED" });

/** How ready a milestone is to be closed, where a script tells it apart (MilestoneReadinessState). */
export const MILESTONE_READINESS = Object.freeze({ READY_TO_CLOSE: "READY_TO_CLOSE", EMPTY: "EMPTY", BLOCKED: "BLOCKED" });

/** What a project does with a session that did not acknowledge its work rules (attribute rules_enforce). */
export const RULES_ENFORCEMENT = Object.freeze({ NONE: "NONE", ACK: "ACK", CHECK: "CHECK" });

/** The states of an update that is under way (UpdateQueueState). */
export const UPDATE_STATE = Object.freeze({ STAGING: "STAGING", PENDING: "PENDING" });

/** The value of an attribute that is a switch. */
export const SWITCH = Object.freeze({ ON: "Y", OFF: "N" });
