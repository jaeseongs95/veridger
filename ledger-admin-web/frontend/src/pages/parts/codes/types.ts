// SPDX-License-Identifier: AGPL-3.0-or-later

export interface CommonCode {
  group: string;
  code: string;
  nameKo: string;
  nameEn: string | null;
  descriptionKo: string | null;
  descriptionEn: string | null;
  sortOrder: number;
  state: string;
  direction: string;
  attributes: Record<string, string>;
}

export interface AttributeSlot {
  slot: number;
  column: string;
  /** The meaning of the column by group; a group that gives it none takes any text. */
  byGroup: Record<string, { nameKo: string; nameEn: string; format: string }>;
}

export interface CodesProps {
  codes: CommonCode[];
  codeVersions: Record<string, number>;
  groups: string[];
  states: string[];
  directions: string[];
  attributeSlots: AttributeSlot[];
  codeAffectedProjects: Record<string, number>;
  operationalGroups: string[];
  codeForm?: object | null;
  codeStateForm?: object | null;
}

export const RELATION_KIND = "RELATION_KIND";

export const codeKey = (code: { group: string; code: string }) => `${code.group}/${code.code}`;
