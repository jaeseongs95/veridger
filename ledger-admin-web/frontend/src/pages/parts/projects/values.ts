// SPDX-License-Identifier: AGPL-3.0-or-later
// The attribute part of the project forms: its values by the field names that the server reads.
import type { AttributeField } from "./types";

export type AttributeValues = Record<string, string | string[]>;

export const valueName = (name: string) => `attr_${name}`;
export const mainName = (name: string) => `attrmain_${name}`;

/** The values a form starts with; an attribute without stored values shows its default. */
export function attributeValues(fields: AttributeField[], stored: Record<string, unknown>): AttributeValues {
  const values: AttributeValues = {};
  for (const { name, def, control } of fields) {
    const found = stored[name];
    const list = Array.isArray(found) ? found.map(String) : def.defaultValue === null ? [] : [def.defaultValue];
    if (control === "checkboxes") values[valueName(name)] = list;
    else if (control === "flag") values[valueName(name)] = list.includes("Y") ? "Y" : "N";
    else values[valueName(name)] = list[0] ?? "";
    if (control === "checkboxes" && def.marksMainCode) {
      const main = stored[`${name}.main`];
      values[mainName(name)] = typeof main === "string" ? main : "";
    }
  }
  return values;
}

/** The stored values of a project, or null when they cannot be read: saving defaults would then replace them. */
export function storedAttributes(json: string | undefined): Record<string, unknown> | null {
  try {
    const value: unknown = JSON.parse(json ?? "");
    return value !== null && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
  } catch (failure) {
    console.error("the stored attributes of the project could not be read", failure);
    return null;
  }
}

/** What is sent: a "check" enforcement cannot go with verification records turned off. */
export function attributeData(fields: AttributeField[], values: AttributeValues, verifyRequired: boolean): AttributeValues {
  const data: AttributeValues = { ...values, attr_names: fields.map((field) => field.name) };
  const enforce = valueName("rules_enforce");
  if (!verifyRequired && data[enforce] === "CHECK") data[enforce] = "NONE";
  return data;
}
