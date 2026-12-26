// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');

const FORMAT_VERSION = 3;
const DEFAULT_TOOL_VERSION = '18.1.0';
const MAX_NAME_BYTES = 512;
const MAX_TOOL_CHARS = 100;
const MAX_FRAMEWORK_CHARS = 32;
const MAX_SUITE_CHARS = 64;
const MAX_PATH_CHARS = 1000;
const MAX_MESSAGE_CHARS = 2000;
/** With at most MAX_PARTS parts, whose names are at most MAX_NAME_BYTES long, a result line stays below 1 MiB. */
const MAX_PART_MESSAGE_CHARS = 500;
const MAX_PARTS = 200;
const MAX_ATTEMPTS = 100;
/** The most tests of one file, and the most test case numbers that its tests link in all. */
const MAX_TESTS = 100000;
const MAX_CASE_IDS = 100;

const LEDGER_ID_RE = /(?<![A-Za-z0-9])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TP|TR|TC(?:-[A-Z][A-Z0-9_]{0,31})?)-[0-9]{1,18}(?![0-9])/g;
/** The number of a test case, as the server issues it; the group is its kind. */
const CASE_ID_RE = /^[A-Z][A-Z0-9_]{0,31}-TC-([A-Z][A-Z0-9_]{0,31})-[0-9]{4,18}$/;
const KIND_RE = /^[A-Z][A-Z0-9_]{0,31}$/;
const CONTROLLING_GLOBAL_RE = /[\p{Cc}\p{Cf}\p{Cs}\p{Co}\p{Cn}\p{Zl}\p{Zp}]/gu;
const INVISIBLE_EDGE_CHAR_RE = /[\s\p{Zs}\u001C-\u001F\u115F\u1160\u3164\uFFA0\u2800\u034F]/u;
/** A character of its own: not white space, a filler, a mark that needs a base character or a blank sign, which is kept beside other text. */
const VISIBLE_GLYPH_RE = /[^\s\p{Zs}\p{Mn}\p{Me}\u001C-\u001F\u115F\u1160\u3164\uFFA0\u2800\u{1D159}\u{13441}\u{13442}]/u;
/** An escape sequence of a terminal: one that sets a color or the like, or one with a text of its own, such as a link or a title. */
const ANSI_ESCAPE_RE = /\u001B(?:\[[0-?]{0,32}[ -/]{0,8}[@-~]|][^\u0007\u001B]*(?:\u0007|\u001B\\))/g;
const FRAMEWORK_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,31}$/;
const SUITE_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;

/** A device name of Windows, also with an extension, a stream or trailing spaces and dots; the same names as SafeFileWriter. */
const RESERVED_WINDOWS_NAME_RE =
  /^(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|CLOCK\$|COM[0-9\u00B9\u00B2\u00B3]|LPT[0-9\u00B9\u00B2\u00B3]) *(?:[.:].*)?$/is;
/** White space and control characters, which a path that a person gives may not have at an edge. */
const PATH_EDGE_CHARS = '[\\u0000-\\u0020\\u007F-\\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]';
const PATH_EDGE_RE = new RegExp(`^${PATH_EDGE_CHARS}|${PATH_EDGE_CHARS}$`);
const BLANK_PATH_RE = new RegExp(`^${PATH_EDGE_CHARS}*$`);
/** A character that embeds, overrides or isolates the direction of text, so that a name reads as another one. */
const DIRECTION_CONTROL_RE = /[\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069]/;

/** The outcomes of a test, as a result line names them. */
const Outcome = Object.freeze({ PASS: 'PASS', FAIL: 'FAIL', ERROR: 'ERROR', SKIP: 'SKIP' });

const OUTCOME_RANK = Object.freeze({
  [Outcome.PASS]: 0,
  [Outcome.SKIP]: 1,
  [Outcome.FAIL]: 2,
  [Outcome.ERROR]: 3
});

/**
 * The numbers of the test cases that a test declares, checked: one text or a list of texts, each exactly as the server issued
 * it. The SDK, the static discovery and through it every reporter come here.
 * @param {unknown} value
 * @returns {readonly string[]}
 */
function checkCaseIds(value) {
  if (value !== null && typeof value === 'object' && !Array.isArray(value)) {
    throw new TypeError("veridgerCase takes the number of a test case, veridgerCase('SHOP-TC-UNIT-0001', callback), and no object: "
      + 'the ledger keeps the title, the purpose and the other fields');
  }
  const ids = Array.isArray(value) ? value : [value];
  if (ids.length === 0) {
    throw new TypeError("veridgerCase needs at least one test case number, such as 'SHOP-TC-UNIT-0001'");
  }
  if (ids.length > MAX_CASE_IDS) {
    throw new TypeError(`veridgerCase takes at most ${MAX_CASE_IDS} test case numbers`);
  }
  const seen = new Set();
  for (const id of ids) {
    if (typeof id !== 'string') {
      throw new TypeError("veridgerCase takes test case numbers as text, such as 'SHOP-TC-UNIT-0001'");
    }
    if (!CASE_ID_RE.test(id)) {
      throw new TypeError(`veridgerCase: ${JSON.stringify(id)} is no test case number, such as 'SHOP-TC-UNIT-0001'`);
    }
    if (seen.has(id)) {
      throw new TypeError(`veridgerCase names the number ${id} twice`);
    }
    seen.add(id);
  }
  return Object.freeze([...ids]);
}

/** Whether the text is written as the number of a test case. */
function isCaseId(text) {
  return CASE_ID_RE.test(text);
}

/** The kind in a checked test case number. */
function kindOfCaseId(caseId) {
  return CASE_ID_RE.exec(caseId)[1];
}

/**
 * The kind that a test file declares, checked.
 * @param {unknown} value
 * @returns {string}
 */
function checkKind(value) {
  if (typeof value !== 'string' || !KIND_RE.test(value)) {
    throw new TypeError(`veridgerKind takes the code of a test case kind, such as veridgerKind('UNIT'), and not ${
      typeof value === 'string' ? JSON.stringify(value) : `a value of the type ${typeof value}`}`);
  }
  return value;
}

function maskLedgerIds(text) {
  if (typeof text !== 'string') {
    return null;
  }
  return text.replace(LEDGER_ID_RE, '[id]');
}

function clipCodePoints(text, maxCodePoints) {
  if (text.length <= maxCodePoints) {
    return text;
  }
  const points = Array.from(text);
  if (points.length <= maxCodePoints) {
    return text;
  }
  return points.slice(0, maxCodePoints).join('');
}

function stripEdges(text) {
  let start = 0;
  let end = text.length;
  while (start < end && INVISIBLE_EDGE_CHAR_RE.test(text[start])) {
    start++;
  }
  while (end > start && INVISIBLE_EDGE_CHAR_RE.test(text[end - 1])) {
    end--;
  }
  return text.slice(start, end);
}

function visibleOrNull(text) {
  return VISIBLE_GLYPH_RE.test(text) ? stripEdges(text) : null;
}

/**
 * One line: line breaks and tabs become spaces, characters that the field may not hold are dropped, and only then is the text put
 * in NFC, since a dropped character may have kept two others apart.
 */
function cleanedSingleLine(raw) {
  return String(raw)
    .replace(/\r\n|[\r\n\t]/g, ' ')
    .replace(CONTROLLING_GLOBAL_RE, '')
    .normalize('NFC');
}

function sanitizeFramework(raw) {
  if (raw == null) {
    return null;
  }
  const trimmed = String(raw).trim();
  if (trimmed.length === 0) {
    return null;
  }
  const masked = maskLedgerIds(trimmed);
  if (!FRAMEWORK_RE.test(masked)) {
    throw new Error('invalid framework name');
  }
  return masked;
}

/** The name of a suite or a variant (`what`) that a person set, or null for a blank one. */
function settingName(raw, what) {
  const text = raw == null ? '' : String(raw).trim();
  if (text.length === 0) {
    return null;
  }
  if (!SUITE_RE.test(text)) {
    throw new Error(`invalid ${what} name ${JSON.stringify(text)}: letters, digits, '.', '_' and '-', at most ${MAX_SUITE_CHARS}`);
  }
  return text;
}

function sanitizeFreeText(raw, maxCodePoints) {
  if (raw == null) {
    return null;
  }
  const trimmed = String(raw).trim();
  if (trimmed.length === 0) {
    return null;
  }
  const cleaned = maskLedgerIds(trimmed).replace(CONTROLLING_GLOBAL_RE, '').trim();
  if (cleaned.length === 0) {
    return null;
  }
  return clipCodePoints(cleaned, maxCodePoints);
}

/** The cleaned path of a file, below `projectRoot` when one is given (the bare name of a file outside it), or null. */
function relativePath(filePath, projectRoot) {
  if (filePath == null) {
    return null;
  }
  let candidate = visibleOrNull(String(filePath));
  if (candidate === null) {
    return null;
  }
  if (projectRoot && path.isAbsolute(candidate)) {
    const resolvedRoot = path.resolve(projectRoot);
    const resolvedFile = path.resolve(candidate);
    if (resolvedFile !== resolvedRoot && isInsideFolder(resolvedRoot, resolvedFile)) {
      candidate = path.relative(resolvedRoot, resolvedFile);
    } else {
      candidate = path.basename(resolvedFile);
    }
  }
  candidate = cleanedSingleLine(candidate).replace(/\\/g, '/');
  while (candidate.startsWith('./')) {
    candidate = candidate.slice(2);
  }
  return visibleOrNull(candidate);
}

/** The path of a file as a test line holds it: without the numbers of a ledger, and none when it is too long. */
function sanitizePath(filePath, projectRoot) {
  const cleaned = maskLedgerIds(relativePath(filePath, projectRoot));
  return cleaned === null || Array.from(cleaned).length > MAX_PATH_CHARS ? null : cleaned;
}

/** Whether `file` is `folder` or below it; a folder whose name only starts with two dots is no way out. */
function isInsideFolder(folder, file) {
  const rel = path.relative(folder, file);
  return rel !== '..' && !rel.startsWith(`..${path.sep}`) && !path.isAbsolute(rel);
}

/** The member of a value that somebody threw, or undefined when it cannot be read: a getter and a proxy may throw as well. */
function memberOf(value, name) {
  try {
    return value[name];
  } catch {
    return undefined;
  }
}

/** What to say of a thrown value whose description threw `failure`. */
function undescribed(failure) {
  const name = memberOf(failure, 'name');
  return `${typeof name === 'string' && name.length > 0 ? name : 'Error'} while describing the error`;
}

/**
 * The text of what a runner gives as an error: a string, an Error, or any other thrown value. An object says its message, its
 * stack or its code, else its own content; `[object Object]` tells nobody anything, so it is never the answer. `emptyText` is
 * the answer for an object that says nothing. It throws for no value, whatever the members of it do.
 */
function errorText(error, emptyText = 'failed without an error message') {
  const isObject = error !== null && typeof error === 'object';
  const said = isObject ? ['message', 'stack', 'code'].map((name) => memberOf(error, name))
    .find((part) => typeof part === 'string' && part.trim().length > 0) : undefined;
  if (said !== undefined) {
    return said;
  }
  try {
    const text = isObject ? JSON.stringify(error) : String(error);
    return isObject && (!text || text === '{}') ? emptyText : text;
  } catch (failure) {
    return undescribed(failure);
  }
}

function sanitizeMessage(raw) {
  if (raw == null) {
    return null;
  }
  const noAnsi = errorText(raw).replace(ANSI_ESCAPE_RE, '');
  const lines = noAnsi.split(/\r?\n/);
  const limit = Math.min(lines.length, 64);
  let first = null;
  for (let i = 0; i < limit; i++) {
    const trimmed = lines[i].trim();
    if (trimmed.length > 0) {
      first = trimmed;
      break;
    }
  }
  if (first === null) {
    return null;
  }
  const cleaned = maskLedgerIds(first).replace(CONTROLLING_GLOBAL_RE, '').trim();
  if (cleaned.length === 0) {
    return null;
  }
  return clipCodePoints(cleaned, MAX_MESSAGE_CHARS);
}

/** Collects the attempts of one run: the same test with the same values, which the runner tried again. */
function createFold() {
  return {
    attempts: 0,
    passed: false,
    lastPassed: false,
    failed: false,
    worst: null,
    worstMessage: null,
    failMessage: null,
    durationMs: null
  };
}

/**
 * Adds a try of the run. `flaky`: the runner folded the failures before a pass into it, so it counts as such a failure and then
 * the pass, and says nothing beside another outcome; `attempts` is the number of all of them.
 */
function addAttemptToFold(fold, attempt) {
  const { outcome, flaky } = attempt;
  if (!Object.hasOwn(OUTCOME_RANK, outcome)) {
    throw new Error(`invalid outcome: ${outcome}`);
  }
  const count = Math.max(1, Math.min(Number.isInteger(attempt.attempts) ? attempt.attempts : 1, MAX_ATTEMPTS));
  fold.attempts = Math.min(MAX_ATTEMPTS, fold.attempts + count);
  const msg = sanitizeMessage(attempt.message);
  if (flaky && outcome === Outcome.PASS) {
    addOutcomeToFold(fold, Outcome.FAIL, msg);
  }
  addOutcomeToFold(fold, outcome, msg);
  if (typeof attempt.durationMs === 'number' && Number.isFinite(attempt.durationMs) && attempt.durationMs >= 0) {
    const rounded = Math.round(attempt.durationMs);
    if (fold.durationMs === null) {
      fold.durationMs = rounded;
    } else {
      const sum = fold.durationMs + rounded;
      fold.durationMs = sum > Number.MAX_SAFE_INTEGER ? Number.MAX_SAFE_INTEGER : sum;
    }
  }
}

/** The message of the worst outcome is the first one that a try with this outcome has, never the one of a lesser outcome. */
function addOutcomeToFold(fold, outcome, msg) {
  fold.lastPassed = outcome === Outcome.PASS;
  if (fold.lastPassed) {
    fold.passed = true;
    return;
  }
  if (outcome !== Outcome.SKIP) {
    fold.failed = true;
    fold.failMessage = fold.failMessage === null ? msg : fold.failMessage;
  }
  if (fold.worst === null || OUTCOME_RANK[outcome] > OUTCOME_RANK[fold.worst]) {
    fold.worst = outcome;
    fold.worstMessage = msg;
  } else if (outcome === fold.worst && fold.worstMessage === null) {
    fold.worstMessage = msg;
  }
}

/** A pass at the end after a failure is a flaky pass; a failure that no later pass follows makes the gravest attempt count. */
function finalizeFold(fold) {
  const tries = Math.max(1, Math.min(fold.attempts, MAX_ATTEMPTS));
  if (fold.lastPassed || (fold.passed && !fold.failed)) {
    const flaky = fold.failed;
    const finalTries = flaky ? Math.max(2, tries) : tries;
    return {
      outcome: Outcome.PASS,
      flaky,
      attempts: finalTries,
      durationMs: fold.durationMs,
      message: flaky ? fold.failMessage : null
    };
  }
  return {
    outcome: fold.worst || Outcome.SKIP,
    flaky: false,
    attempts: tries,
    durationMs: fold.durationMs,
    message: fold.worstMessage
  };
}

/**
 * One result of several runs that are no retries of each other: a failing one is never hidden as a flaky PASS. The worst
 * FAIL/ERROR wins, else PASS (flaky when a run passed only on a retry), else SKIP; the message is the first one that a run with this
 * outcome has. Attempts and durations add up.
 */
function joinRuns(runs) {
  let attempts = 0;
  let durationMs = null;
  let worst = null;
  let flaky = null;
  let passed = false;
  let skipMessage = null;
  for (const run of runs) {
    attempts = Math.min(MAX_ATTEMPTS, attempts + run.attempts);
    if (typeof run.durationMs === 'number') {
      durationMs = durationMs === null ? run.durationMs : Math.min(Number.MAX_SAFE_INTEGER, durationMs + run.durationMs);
    }
    if (run.outcome === Outcome.PASS) {
      passed = true;
      if (run.flaky && flaky === null) {
        flaky = run;
      }
    } else if (run.outcome === Outcome.SKIP) {
      if (skipMessage === null && run.message) {
        skipMessage = run.message;
      }
    } else if (worst === null || OUTCOME_RANK[run.outcome] > OUTCOME_RANK[worst.outcome]
      || (run.outcome === worst.outcome && !worst.message)) {
      worst = run;
    }
  }
  const tries = Math.max(1, attempts);
  if (worst !== null) {
    return { outcome: worst.outcome, flaky: false, attempts: tries, durationMs, message: worst.message };
  }
  if (passed) {
    return {
      outcome: Outcome.PASS,
      flaky: flaky !== null,
      attempts: flaky !== null ? Math.max(2, tries) : tries,
      durationMs,
      message: flaky !== null ? flaky.message : null
    };
  }
  return { outcome: Outcome.SKIP, flaky: false, attempts: tries, durationMs, message: skipMessage };
}

/** Where the parts of an outcome stand in a result line; a part that is not named here keeps its place behind them. */
const PART_ORDER = Object.freeze({ [Outcome.ERROR]: 0, [Outcome.FAIL]: 1 });

/**
 * The result of a test from its runs, each a finalized fold with the name of its `part`: the joined result with its `parts`,
 * the failed ones first. Runs of one part name are one part, told apart from each other by nothing.
 */
function resultOfRuns(runs) {
  const byPart = new Map();
  for (const run of runs) {
    const name = displayName(run.part);
    const sameName = byPart.get(name);
    if (sameName) {
      sameName.push(run);
    } else {
      byPart.set(name, [run]);
    }
  }
  const place = (part) => PART_ORDER[part.outcome] ?? 2;
  const parts = Array.from(byPart, ([name, partRuns]) => ({ name, ...joinRuns(partRuns) }))
    .sort((one, other) => place(one) - place(other));
  return { ...joinRuns(runs), parts };
}

/** The first line of every file: the tool, the suite and, when one is set, the variant of the run. */
function formatHeaderLine({ tool, toolVersion, suite, variant }) {
  const obj = {
    format_version: FORMAT_VERSION,
    kind: 'header'
  };
  const safeTool = sanitizeFreeText(tool, MAX_TOOL_CHARS);
  if (safeTool !== null) {
    obj.tool = safeTool;
  }
  const safeVersion = sanitizeFreeText(toolVersion == null ? DEFAULT_TOOL_VERSION : toolVersion, MAX_TOOL_CHARS);
  if (safeVersion !== null) {
    obj.tool_version = safeVersion;
  }
  obj.suite = suite;
  if (variant != null) {
    obj.variant = variant;
  }
  return JSON.stringify(obj);
}

function formatTestLine(entry) {
  const obj = {
    format_version: FORMAT_VERSION,
    kind: 'test',
    name: displayName(entry.name),
    case_kind: checkKind(entry.kind),
    case_ids: entry.caseIds
  };
  const fw = sanitizeFramework(entry.framework);
  if (fw !== null) {
    obj.framework = fw;
  }
  const relPath = sanitizePath(entry.path);
  if (relPath !== null) {
    obj.path = relPath;
  }
  if (entry.disabled === true) {
    obj.disabled = true;
  }
  return JSON.stringify(obj);
}

/** Adds the duration and the message of a joined result to its object in a result line. */
function addMeasures(obj, { durationMs, message }, maxMessageChars) {
  if (durationMs !== null) {
    obj.duration_ms = durationMs;
  }
  const text = sanitizeMessage(message);
  if (text !== null) {
    obj.message = clipCodePoints(text, maxMessageChars);
  }
}

/** The result line of the case `caseId` from the result of its test (see resultOfRuns). */
function formatResultLine(caseId, result) {
  const obj = {
    format_version: FORMAT_VERSION,
    kind: 'result',
    case_id: caseId,
    outcome: result.outcome
  };
  if (result.flaky) {
    obj.flaky = true;
  }
  if (result.attempts !== 1) {
    obj.attempts = result.attempts;
  }
  addMeasures(obj, result, MAX_MESSAGE_CHARS);
  if (result.parts.length > 1) {
    obj.part_count = result.parts.length;
    obj.parts = result.parts.slice(0, MAX_PARTS).map((part) => {
      const line = { name: part.name, outcome: part.outcome };
      if (part.flaky) {
        line.flaky = true;
      }
      addMeasures(line, part, MAX_PART_MESSAGE_CHARS);
      return line;
    });
  }
  return JSON.stringify(obj);
}

function isUncOrDevicePath(raw) {
  if (raw.length < 2) {
    return false;
  }
  const c0 = raw.charCodeAt(0);
  const c1 = raw.charCodeAt(1);
  return (c0 === 92 || c0 === 47) && (c1 === 92 || c1 === 47);
}

function isDriveRelativePath(raw) {
  if (raw.length < 2) {
    return false;
  }
  const drive = raw.charCodeAt(0);
  const isLetter = (drive >= 65 && drive <= 90) || (drive >= 97 && drive <= 122);
  if (!isLetter || raw.charCodeAt(1) !== 58) {
    return false;
  }
  return raw.length === 2 || (raw.charCodeAt(2) !== 92 && raw.charCodeAt(2) !== 47);
}

/** Whether a path starts with the prefix `\??\` that Windows passes through to the object manager. */
function isObjectManagerPath(raw) {
  return /^[\\/]\?\?(?:[\\/]|$)/.test(raw);
}

/**
 * Refuses a parent-directory segment of `absolute` that steps back out of a symbolic link, a junction or a file: a POSIX system
 * resolves the link before its parent, so the folder reached would not be the one the normalized path names.
 * @param {string} absolute
 * @param {string} kind
 */
function rejectLinksSteppedOutOf(absolute, kind) {
  const parsed = path.parse(absolute);
  const segments = absolute.slice(parsed.root.length).split(/[\\/]+/).filter((segment) => segment.length > 0);
  let current = parsed.root;
  for (const seg of segments) {
    if (seg === '..') {
      const stat = lstatOrNull(current);
      if (stat !== null && stat.isSymbolicLink()) {
        throw new Error(`refusing to step back out of a symlink or junction in ${kind}: ${current}`);
      }
      if (stat !== null && !stat.isDirectory()) {
        throw new Error(`refusing to step back over a file in ${kind}: ${current}`);
      }
      current = path.dirname(current);
    } else if (seg !== '.') {
      current = path.join(current, seg);
    }
  }
}

/**
 * The absolute path of a path a person gave, a relative one below `baseFolder` (the current directory by default): refused
 * when it is blank, starts or ends with white space or a control character (which one program would cut and another keep, so that
 * they would open two files), holds a NUL or a character that changes the direction of text, is a UNC or device path, is relative to the current
 * directory of a drive, or names a Windows device or an alternate data stream (a colon outside the drive) in any segment.
 * The text is checked as given, before anything resolves it. Refused on every system, so a path names the same thing
 * everywhere. Links are looked at by the caller.
 */
function validateSafePath(rawPath, label, baseFolder) {
  const kind = label || 'path';
  if (typeof rawPath !== 'string' || BLANK_PATH_RE.test(rawPath)) {
    throw new Error(`${kind} must not be blank`);
  }
  if (rawPath.includes('\0')) {
    throw new Error(`${kind} must not contain NUL character`);
  }
  if (PATH_EDGE_RE.test(rawPath)) {
    throw new Error(`${kind} must not start or end with white space or a control character`);
  }
  if (DIRECTION_CONTROL_RE.test(rawPath)) {
    throw new Error(`${kind} must not contain a character that changes the direction of text`);
  }
  if (isUncOrDevicePath(rawPath) || isObjectManagerPath(rawPath)) {
    throw new Error(`UNC and device ${kind}s are not permitted`);
  }
  if (isDriveRelativePath(rawPath)) {
    throw new Error(`drive-relative ${kind}s are not permitted`);
  }
  const rawParts = rawPath.split(/[\\/]+/);
  for (let i = 0; i < rawParts.length; i++) {
    const seg = rawParts[i];
    if (seg.length === 0) {
      continue;
    }
    if (RESERVED_WINDOWS_NAME_RE.test(seg)) {
      throw new Error(`reserved device name in ${kind}: ${seg}`);
    }
    const isDrive = i === 0 && /^[A-Za-z]:$/.test(seg);
    if (seg.includes(':') && !isDrive) {
      throw new Error(`alternate data streams are not permitted in ${kind}: ${seg}`);
    }
  }
  const base = path.resolve(baseFolder || process.cwd());
  const absolute = path.isAbsolute(rawPath) ? rawPath : `${base}${path.sep}${rawPath}`;
  // a path of Windows that starts at the root names no drive: it is on the drive of the base, not on the current one
  const { root } = path.parse(absolute);
  rejectLinksSteppedOutOf(path.resolve(base, root) + absolute.slice(root.length), kind);
  const resolved = path.resolve(base, rawPath);
  const parsed = path.parse(resolved);
  if (parsed.root.startsWith('\\\\') || parsed.root.startsWith('//')) {
    throw new Error(`UNC root ${kind}s are not permitted`);
  }
  const withoutRoot = resolved.slice(parsed.root.length);
  const segments = withoutRoot.split(/[\\/]+/).filter((segment) => segment.length > 0);
  for (const seg of segments) {
    if (RESERVED_WINDOWS_NAME_RE.test(seg)) {
      throw new Error(`reserved device name in ${kind}: ${seg}`);
    }
    if (seg.includes(':')) {
      throw new Error(`alternate data streams are not permitted in ${kind}: ${seg}`);
    }
  }
  return resolved;
}

/** The absolute path of the folder of a project that a person or a runner gave: a folder that is there and not reached by a link. */
function validateProjectRoot(rawPath) {
  const resolved = validateSafePath(rawPath, 'root path');
  rejectLinksAlongAncestors(resolved);
  if (lstatOrNull(resolved) === null) {
    throw new Error(`the root path is no folder: ${rawPath}`);
  }
  return resolved;
}

function validateOutputPath(rawPath) {
  const resolved = validateSafePath(rawPath, 'output path');
  const parsed = path.parse(resolved);
  if (resolved === parsed.root) {
    throw new Error('output path must not be filesystem root');
  }
  return resolved;
}

function lstatOrNull(target) {
  try {
    return fs.lstatSync(target, { bigint: true });
  } catch (err) {
    if (err && err.code === 'ENOENT') {
      return null;
    }
    throw err;
  }
}

/** The result of `action(fd)`; the file is closed whatever happens, and a failed close never replaces the error of the action. */
function withDescriptor(fd, action) {
  let result;
  try {
    result = action(fd);
  } catch (err) {
    try {
      fs.closeSync(fd);
    } catch (closeErr) {
      attachSuppressed(err, closeErr);
    }
    throw err;
  }
  fs.closeSync(fd);
  return result;
}

/** Creates a file that must not exist yet, readable by the owner only, with the text; it is closed whatever happens. */
function writeNewFile(file, text, onOpen) {
  withDescriptor(fs.openSync(file, 'wx', 0o600), (fd) => {
    onOpen(fd);
    fs.writeFileSync(fd, text, 'utf8');
  });
}

/**
 * Removes the file that this program created at `file`, and no other one: a folder above may lead somewhere else by now, where a
 * file of the same name belongs to somebody else. `created` is what the open file said of itself, or null when it did not. Throws
 * when that file is not surely the one at this path, and then nothing is removed.
 */
function removeCreatedFile(file, created) {
  const now = lstatOrNull(file);
  if (created === null || now === null || !isSameFile(created, now)) {
    throw new Error(`the temporary file ${file} is not surely the one at this path any more, so it was not removed`);
  }
  fs.unlinkSync(file);
}

/**
 * Requires every existing component of the absolute path to be no link and every one above the last to be a folder; with
 * `leafIsFolder` the last one as well.
 * @param {string} targetPath
 * @param {boolean} leafIsFolder
 */
function rejectLinksAlong(targetPath, leafIsFolder) {
  const parsed = path.parse(targetPath);
  const remainder = targetPath.slice(parsed.root.length);
  const segments = remainder.split(/[\\/]+/).filter((segment) => segment.length > 0);
  let current = parsed.root;
  for (let idx = 0; idx < segments.length; idx++) {
    current = path.join(current, segments[idx]);
    const isLeaf = idx === segments.length - 1;
    const stat = lstatOrNull(current);
    if (stat === null) {
      continue;
    }
    if (stat.isSymbolicLink()) {
      throw new Error(`refusing to traverse symlink or junction: ${current}`);
    }
    if ((leafIsFolder || !isLeaf) && !stat.isDirectory()) {
      throw new Error(`ancestor is not a directory: ${current}`);
    }
  }
}

/** @param {string} dirPath absolute directory path whose existing components must be real directories */
function rejectLinksAlongAncestors(dirPath) {
  rejectLinksAlong(dirPath, true);
}

/** @param {string} targetPath absolute path whose existing components must not be links */
function rejectLinksAlongPath(targetPath) {
  rejectLinksAlong(targetPath, false);
}

function rejectSymlinkOrDirectory(target) {
  const stat = lstatOrNull(target);
  if (stat === null) {
    return;
  }
  if (stat.isSymbolicLink()) {
    throw new Error(`refusing to write through symlink: ${target}`);
  }
  if (stat.isDirectory()) {
    throw new Error(`output target is a directory: ${target}`);
  }
}

function formatErrorDetail(error) {
  try {
    if (error && typeof error === 'object' && typeof error.message === 'string' && error.message.length > 0) {
      return error.message;
    }
    return String(error);
  } catch (formatErr) {
    const name = memberOf(formatErr, 'name');
    return `[unformattable error: ${typeof name === 'string' ? name : 'unknown'}]`;
  }
}

/**
 * Writes one warning line to the standard error stream. A stream that is gone or broken never replaces the error or the
 * result that the caller is about: the failure is answered, and there is no other place to tell it.
 */
function warn(text) {
  try {
    process.stderr.write(`[veridger-js-adapter] WARN: ${text}\n`);
    return null;
  } catch (streamFailure) {
    return streamFailure;
  }
}

function tryPushSuppressed(primaryError, secondaryError) {
  if (primaryError === null || typeof primaryError !== 'object' || !Object.isExtensible(primaryError)) {
    return false;
  }
  try {
    const desc = Object.getOwnPropertyDescriptor(primaryError, 'suppressed');
    if (desc === undefined) {
      Object.defineProperty(primaryError, 'suppressed', {
        value: [secondaryError],
        writable: true,
        enumerable: true,
        configurable: true
      });
      return true;
    }
    if ('get' in desc && !desc.get) {
      return false;
    }
    const current = primaryError.suppressed;
    if (current === undefined) {
      if ('value' in desc && !desc.writable) {
        return false;
      }
      if (!('value' in desc) && !desc.set) {
        return false;
      }
      primaryError.suppressed = [secondaryError];
      return Array.isArray(primaryError.suppressed);
    }
    if (Array.isArray(current) && Object.isExtensible(current)) {
      current.push(secondaryError);
      return true;
    }
    return false;
  } catch (attachErr) {
    // Never replace primaryError with a secondary attachment error; report both failures to stderr.
    warn(`unable to attach cleanup error: ${formatErrorDetail(attachErr)}`);
    return false;
  }
}

function attachSuppressed(primaryError, secondaryError) {
  // a frozen, primitive, falsy, or non-writable primary error cannot carry it: the secondary failure is said instead,
  // and the primary one is never replaced or dropped
  if (tryPushSuppressed(primaryError, secondaryError)) {
    return;
  }
  warn(`a second failure during cleanup: ${formatErrorDetail(secondaryError)}`);
}

/** An error with the failure behind it as its `cause`. */
function errorCausedBy(cause, message) {
  return new Error(message, { cause });
}

const UNNAMED_TEST = '(unnamed test)';

/** The start of `text` of at most `maxBytes` UTF-8 bytes, cut at a whole code point. */
function clipUtf8(text, maxBytes) {
  let kept = '';
  let bytes = 0;
  for (const ch of text) {
    bytes += Buffer.byteLength(ch, 'utf8');
    if (bytes > maxBytes) {
      break;
    }
    kept += ch;
  }
  return kept;
}

/**
 * The name of a test or a part as the manifest holds it. A name is there to be read and to tell two tests apart, so whatever
 * it holds, it never costs the output file of the whole run: line breaks and tabs become spaces, characters that a name may
 * not hold are dropped, and a name of more than MAX_NAME_BYTES keeps its start and ends with `~` and the first 16 hex digits
 * of the SHA-256 of the whole, so that two long names stay two; nothing is trimmed after the cut. The pytest adapter has the
 * same rules.
 */
function displayName(raw) {
  const name = visibleOrNull(cleanedSingleLine(raw == null ? '' : raw)) || UNNAMED_TEST;
  if (Buffer.byteLength(name, 'utf8') <= MAX_NAME_BYTES) {
    return name;
  }
  const digest = `~${crypto.createHash('sha256').update(name, 'utf8').digest('hex').slice(0, 16)}`;
  return `${clipUtf8(name, MAX_NAME_BYTES - digest.length)}${digest}`;
}

function writeNdjsonAtomically(rawPath, lines) {
  return writeTextAtomically(rawPath, `${lines.join('\n')}\n`);
}

/** Writes the text to the path that a person gave, through a new file beside it, so that no half of it is ever there. */
function writeTextAtomically(rawPath, text) {
  const target = validateOutputPath(rawPath);
  const parent = path.dirname(target);
  rejectLinksAlongAncestors(parent);
  fs.mkdirSync(parent, { recursive: true });
  rejectLinksAlongAncestors(parent);
  rejectSymlinkOrDirectory(target);

  const unique = `${process.pid}-${crypto.randomUUID()}`;
  const tempPath = path.join(parent, `.veridger-adapter-${unique}.tmp`);
  let isCreated = false;
  let created = null;
  try {
    writeNewFile(tempPath, text, (fd) => {
      isCreated = true;
      created = fs.fstatSync(fd, { bigint: true });
    });
    rejectLinksAlongAncestors(parent);
    rejectSymlinkOrDirectory(target);
    fs.renameSync(tempPath, target);
    return target;
  } catch (err) {
    // a temporary file that is left behind is told with the error that caused it
    if (isCreated) {
      try {
        removeCreatedFile(tempPath, created);
      } catch (cleanupErr) {
        attachSuppressed(err, cleanupErr);
      }
    }
    throw err;
  }
}

/**
 * The bytes of the plain file at `file`, a path as validateSafePath takes it, at most `maxBytes`: every folder above it must be a plain folder, it is looked at
 * without following a link, then opened (with O_NOFOLLOW where the system has it), and the opened file must be the one looked
 * at (same device and inode). O_NOFOLLOW says nothing of the folders above the file and does not exist on every system, so the
 * folders and the file are looked at again while the file is open, before any of its bytes is given: a file or a folder swapped
 * for a link or another one since an earlier check is refused. A missing file throws an error whose code is ENOENT.
 */
function readPlainFileSync(file, maxBytes) {
  const target = validateSafePath(file, 'file path');
  const folder = path.dirname(target);
  rejectLinksAlongAncestors(folder);
  const before = fs.lstatSync(target, { bigint: true });
  if (before.isSymbolicLink() || !before.isFile()) {
    throw new Error('not a regular file');
  }
  return withDescriptor(fs.openSync(target, fs.constants.O_RDONLY | (fs.constants.O_NOFOLLOW || 0)), (fd) => {
    const opened = fs.fstatSync(fd, { bigint: true });
    rejectLinksAlongAncestors(folder);
    const after = lstatOrNull(target);
    if (!opened.isFile() || !isSameFile(opened, before) || after === null || !isSameFile(opened, after)) {
      throw new Error('changed while it was read');
    }
    if (opened.size > BigInt(maxBytes)) {
      throw new Error(`larger than ${maxBytes} bytes`);
    }
    // one byte more than the file has, to see that it did not grow
    const size = Number(opened.size);
    const buffer = Buffer.alloc(size + 1);
    let length = 0;
    for (;;) {
      const read = fs.readSync(fd, buffer, length, buffer.length - length, length);
      if (read === 0 || length + read >= buffer.length) {
        length += read;
        break;
      }
      length += read;
    }
    if (length > size) {
      throw new Error('changed while it was read');
    }
    return buffer.subarray(0, length);
  });
}

function isSameFile(one, other) {
  return !other.isSymbolicLink() && one.dev === other.dev && one.ino === other.ino;
}

/**
 * The tests of a manifest by name, with every problem of what they declare. A problem does not stop the collection: all of
 * them are told at once, and then nothing is written.
 */
class TestCollection {
  constructor() {
    this._tests = new Map();
    this._testOfCase = new Map();
    this._problems = new Map();
  }

  get tests() {
    return Array.from(this._tests.values());
  }

  /** The entry of the test with this name, or null. */
  find(name) {
    return this._tests.get(displayName(name)) || null;
  }

  /** `ofKind`: a problem of a kind alone, which says nothing against the results. */
  addProblem(text, ofKind = false) {
    this._problems.set(text, ofKind && this._problems.get(text) !== false);
  }

  /**
   * Adds a test, or one more run of a test that is known; answers the entry that is kept. A test whose runs are not all
   * disabled is not disabled. `kind` is null when the file declares none, and undefined when what it declares was refused, which
   * is told already.
   */
  add({ name, kind, caseIds, framework, path: relPath, disabled }) {
    const shown = displayName(name);
    const known = this._tests.get(shown);
    if (known) {
      if (known.caseIds.join() !== caseIds.join()) {
        this.addProblem(`two tests with different test case numbers have the name ${shown}: give them different titles`);
      }
      if (typeof known.kind === 'string' && typeof kind === 'string' && known.kind !== kind) {
        this.addProblem(`two tests of the kinds ${known.kind} and ${kind} have the name ${shown}: give them different titles`, true);
      }
      known.disabled = known.disabled && disabled;
      return known;
    }
    if (this._tests.size >= MAX_TESTS) {
      throw new Error(`test count exceeds limit ${MAX_TESTS}`);
    }
    const entry = { name: shown, kind, caseIds, framework, path: relPath, disabled };
    this._tests.set(shown, entry);
    if (kind === null) {
      this.addProblem(`${relPath || shown}: the kind of its tests is missing: call veridgerKind('UNIT') once at the top of the `
        + 'file, with the code of their kind', true);
    }
    for (const caseId of caseIds) {
      const other = this._testOfCase.get(caseId);
      if (other) {
        this.addProblem(`the number ${caseId} is on two tests, and a test case belongs to one: ${other.name} and ${shown}`);
      } else {
        this._testOfCase.set(caseId, entry);
      }
      if (typeof kind === 'string' && kindOfCaseId(caseId) !== kind) {
        this.addProblem(`${shown}: the number ${caseId} is of the kind ${kindOfCaseId(caseId)}, but the file declares the kind ${kind}`,
          true);
      }
    }
    if (this._testOfCase.size > MAX_TESTS) {
      throw new Error(`the tests have more than ${MAX_TESTS} test case numbers in all`);
    }
    return entry;
  }

  /** Throws one error with every problem found; `withKinds` counts the problems of kinds too. */
  requireNoProblems(withKinds) {
    const counted = Array.from(this._problems).filter(([, ofKind]) => withKinds || !ofKind).map(([text]) => text);
    if (counted.length > 0) {
      throw new Error(`nothing was written, because of what the tests declare:\n${counted.map((text) => `- ${text}`).join('\n')}`);
    }
  }
}

module.exports = {
  Outcome,
  FORMAT_VERSION,
  DEFAULT_TOOL_VERSION,
  MAX_NAME_BYTES,
  MAX_TOOL_CHARS,
  MAX_FRAMEWORK_CHARS,
  MAX_SUITE_CHARS,
  MAX_PATH_CHARS,
  MAX_MESSAGE_CHARS,
  MAX_PART_MESSAGE_CHARS,
  MAX_PARTS,
  MAX_ATTEMPTS,
  MAX_TESTS,
  MAX_CASE_IDS,
  checkCaseIds,
  checkKind,
  isCaseId,
  displayName,
  warn,
  sanitizeFreeText,
  sanitizeFramework,
  settingName,
  relativePath,
  sanitizePath,
  sanitizeMessage,
  memberOf,
  errorText,
  errorCausedBy,
  createFold,
  addAttemptToFold,
  finalizeFold,
  resultOfRuns,
  formatHeaderLine,
  formatTestLine,
  formatResultLine,
  validateSafePath,
  rejectLinksAlongPath,
  validateProjectRoot,
  validateOutputPath,
  isInsideFolder,
  readPlainFileSync,
  writeNdjsonAtomically,
  writeTextAtomically,
  TestCollection
};
