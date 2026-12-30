// SPDX-License-Identifier: AGPL-3.0-or-later
import type { ProjectView } from "@/lib/types";

export interface Project extends ProjectView {
  version: number;
  attributes: Record<string, string[]>;
  testsEnabled: boolean;
  testGate: boolean;
}

export interface AttributeDef {
  name: string;
  nameKo: string;
  nameEn: string | null;
  type: string;
  codeGroup: string | null;
  multiUse: number;
  maxCount: number;
  defaultValue: string | null;
  showWhen: string | null;
  sortOrder: number;
  state: string;
  version: number;
  multi: boolean;
  required: boolean;
  system: boolean;
  marksMainCode: boolean;
}

export interface AttributeField {
  name: string;
  def: AttributeDef;
  control: "checkboxes" | "select" | "flag" | "number" | "date" | "text";
  codes: { code: { value: string }; nameKo: string; nameEn: string | null }[];
  /** Codes that turn test cases on when they are checked. */
  suggestTests: string[];
}

export interface ProjectsProps {
  projects: Project[];
  defaultShown: string;
  activeProjectCount: number;
  inactiveProjectCount: number;
  verificationOff: string[];
  attributeFields: AttributeField[];
  attributeHeaders: AttributeDef[];
  projectAttrJson: Record<string, string>;
  projectUnackedCounts: Record<string, number>;
  minWorkRuleHookVersion: string;
  refusedRow?: { id: string; version: number } | null;
  projectForm?: object | null;
  editForm?: object | null;
}
