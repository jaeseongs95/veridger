// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const crypto = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');

const FORMAT_VERSION = 2;
const DEFAULT_TOOL_VERSION = '18.0.0';
const MAX_KEY_BYTES = 512;
const MAX_TOOL_CHARS = 100;
const MAX_FRAMEWORK_CHARS = 32;
const MAX_TITLE_CHARS = 300;
const MAX_PURPOSE_CHARS = 2000;
const MAX_PRECONDITIONS_CHARS = 2000;
const MAX_STEPS_CHARS = 4000;
const MAX_EXPECTED_RESULT_CHARS = 2000;
const MAX_PATH_CHARS = 1000;
const MAX_TAG_COUNT = 100;
const MAX_TAGS_JOINED_CHARS = 1000;
const MAX_MESSAGE_CHARS = 2000;
const MAX_ATTEMPTS = 100;
const MAX_CASES = 100000;

const LEDGER_ID_RE = /(?<![A-Za-z0-9_])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TP|TR|TC(?:-[A-Z][A-Z0-9_]{0,31})?)-[0-9]{1,18}(?![0-9])/g;
const LEDGER_ID_TEST_RE = /(?<![A-Za-z0-9_])[A-Z][A-Z0-9_]{0,31}-(?:I|D|S|T|ADR|VER|TP|TR|TC(?:-[A-Z][A-Z0-9_]{0,31})?)-[0-9]{1,18}(?![0-9])/;
const CASE_KIND_RE = /^[A-Z][A-Z0-9_]{0,31}$/;
const PRIORITY_SET = new Set(['P1', 'P2', 'P3']);
const CONTROLLING_RE = /[\p{Cc}\p{Cf}\p{Cs}\p{Co}\p{Cn}\p{Zl}\p{Zp}]/u;
const CONTROLLING_GLOBAL_RE = /[\p{Cc}\p{Cf}\p{Cs}\p{Co}\p{Cn}\p{Zl}\p{Zp}]/gu;
const INVISIBLE_EDGE_CHAR_RE = /[\s\p{Zs}\u001C-\u001F\u115F\u1160\u3164\uFFA0\u2800\u034F]/u;
/** A character of its own: not white space, a filler or a mark that needs a base character. */
const VISIBLE_GLYPH_RE = /[^\s\p{Zs}\p{Mn}\p{Me}\u001C-\u001F\u115F\u1160\u3164\uFFA0\u2800]/u;
const ANSI_ESCAPE_RE = /\u001B\[[0-?]{0,32}[ -/]{0,8}[@-~]/g;
const FRAMEWORK_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,31}$/;

/** A device name of Windows, also with an extension, a stream or trailing spaces and dots; the same names as PathGuards. */
const RESERVED_WINDOWS_NAME_RE =
  /^(?:CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|CLOCK\$|COM[0-9\u00B9\u00B2\u00B3]|LPT[0-9\u00B9\u00B2\u00B3]) *(?:[.:].*)?$/is;
/** A character that embeds, overrides or isolates the direction of text, so that a name reads as another one. */
const DIRECTION_CONTROL_RE = /[\u061C\u200E\u200F\u202A-\u202E\u2066-\u2069]/;

const OUTCOME_RANK = Object.freeze({
  PASS: 0,
  SKIP: 1,
  FAIL: 2,
  ERROR: 3
});

/**
 * The text of a one-line field in NFC without its invisible edges, or null when none is given or nothing in it is visible. A
 * control or format character is refused, also at an edge: it is looked for before the edges are cut.
 */
function strictText(raw, field) {
  if (raw == null) {
    return null;
  }
  const normalized = String(raw).normalize('NFC');
  if (CONTROLLING_RE.test(normalized)) {
    throw new Error(`${field} contains forbidden control or format characters`);
  }
  return VISIBLE_GLYPH_RE.test(normalized) ? stripEdges(normalized) : null;
}

function checkIdentifierText(raw, field) {
  if (typeof raw !== 'string') {
    throw new Error(`${field} is required`);
  }
  const checked = strictText(raw, field);
  if (checked === null) {
    throw new Error(`${field} must not be blank`);
  }
  if (LEDGER_ID_TEST_RE.test(checked)) {
    throw new Error(`${field} must not contain a ledger ID`);
  }
  return checked;
}

function normalizeTestRef(raw) {
  const checked = checkIdentifierText(raw, 'test_ref');
  if (Buffer.byteLength(checked, 'utf8') > MAX_KEY_BYTES) {
    throw new Error(`test_ref exceeds ${MAX_KEY_BYTES} UTF-8 bytes`);
  }
  return checked;
}

/** A case always has a kind (declared, or from the test kind map), so a missing one is refused. */
function normalizeCaseKind(raw) {
  const kind = strictText(raw, 'case_kind');
  if (kind === null) {
    throw new Error('case_kind is required');
  }
  if (!CASE_KIND_RE.test(kind)) {
    throw new Error(`invalid case_kind: ${kind}`);
  }
  return kind;
}

/** The priority `P1`, `P2` or `P3` (case-sensitive), or null when the text has no visible character. */
function normalizePriority(raw) {
  const priority = strictText(raw, 'priority');
  if (priority === null) {
    return null;
  }
  if (!PRIORITY_SET.has(priority)) {
    throw new Error(`invalid priority: ${priority}`);
  }
  return priority;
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

function stripControllingMultiLine(text) {
  return text.replace(CONTROLLING_GLOBAL_RE, (ch) => (ch === '\n' || ch === '\t' ? ch : ''));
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

/** The text clipped to `maxCodePoints` and trimmed again, or null when nothing visible is left. */
function clippedOrNull(text, maxCodePoints) {
  const visible = visibleOrNull(text);
  return visible === null ? null : visibleOrNull(clipCodePoints(visible, maxCodePoints));
}

/** One line: line breaks and tabs become spaces, characters that the field may not hold are dropped. */
function cleanedSingleLine(raw) {
  return String(raw)
    .replace(/\r\n|[\r\n\t]/g, ' ')
    .normalize('NFC')
    .replace(CONTROLLING_GLOBAL_RE, '');
}

function sanitizeQaSingleLine(raw, maxCodePoints) {
  return raw == null ? null : clippedOrNull(cleanedSingleLine(raw), maxCodePoints);
}

function sanitizeQaMultiLine(raw, maxCodePoints) {
  if (raw == null) {
    return null;
  }
  const lines = String(raw).replace(/\r\n?/g, '\n').normalize('NFC');
  return clippedOrNull(stripControllingMultiLine(lines), maxCodePoints);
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

function sanitizePath(filePath, projectRoot) {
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
  const cleaned = visibleOrNull(maskLedgerIds(candidate));
  if (cleaned === null || Array.from(cleaned).length > MAX_PATH_CHARS) {
    return null;
  }
  return cleaned;
}

/** Whether `file` is `folder` or below it; a folder whose name only starts with two dots is no way out. */
function isInsideFolder(folder, file) {
  const rel = path.relative(folder, file);
  return rel !== '..' && !rel.startsWith(`..${path.sep}`) && !path.isAbsolute(rel);
}

/**
 * The text of what a runner gives as an error: a string, an Error, or any other thrown value. An object says its message, its
 * stack or its code, else its own content; `[object Object]` tells nobody anything, so it is never the answer. `emptyText` is
 * the answer for an object that says nothing.
 */
function errorText(error, emptyText = 'failed without an error message') {
  if (error === null || typeof error !== 'object') {
    return String(error);
  }
  const parts = [error.message, error.stack, error.code]
    .filter((part) => typeof part === 'string' && part.trim().length > 0);
  if (parts.length > 0) {
    return parts[0];
  }
  let serialized;
  try {
    serialized = JSON.stringify(error);
  } catch (circular) {
    serialized = `${circular && circular.name ? circular.name : 'Error'} while describing the error`;
  }
  return serialized && serialized !== '{}' ? serialized : emptyText;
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

/**
 * The tags as a person declares them (`veridgerCase`, the meta of a test): a list, or one tag as a plain string, which is
 * the list of that one tag. Anything else is given on as it is, for `normalizeTags` to refuse.
 */
function declaredTags(raw) {
  return typeof raw === 'string' ? [raw] : raw;
}

/** The tags of a case, sorted and unique; null is none, and a value that is no list is refused, never dropped. */
function normalizeTags(rawTags) {
  if (rawTags == null) {
    return [];
  }
  if (!Array.isArray(rawTags)) {
    throw new Error('tags must be a list of strings');
  }
  const unique = new Set();
  for (const item of rawTags) {
    const checked = checkIdentifierText(item, 'tags');
    if (checked.includes(',')) {
      throw new Error('tag must not contain a comma');
    }
    unique.add(checked);
  }
  const sorted = Array.from(unique).sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  if (sorted.length > MAX_TAG_COUNT) {
    throw new Error(`more than ${MAX_TAG_COUNT} tags on one case`);
  }
  // code points, as the server counts the joined tags (its column counts characters), not the UTF-16 units of .length
  if ([...sorted.join(',')].length > MAX_TAGS_JOINED_CHARS) {
    throw new Error(`joined tags exceed ${MAX_TAGS_JOINED_CHARS} characters`);
  }
  return sorted;
}

function createFold(testRef) {
  return {
    testRef: normalizeTestRef(testRef),
    attempts: 0,
    passed: false,
    failed: false,
    worst: null,
    worstMessage: null,
    failMessage: null,
    durationMs: null
  };
}

function addAttemptToFold(fold, attempt) {
  const outcome = attempt.outcome;
  if (!(outcome in OUTCOME_RANK)) {
    throw new Error(`invalid outcome: ${outcome}`);
  }
  const count = Math.max(1, Math.min(Number.isInteger(attempt.attempts) ? attempt.attempts : 1, MAX_ATTEMPTS));
  fold.attempts = Math.min(MAX_ATTEMPTS, fold.attempts + count);
  const msg = sanitizeMessage(attempt.message);
  if (attempt.flaky) {
    fold.failed = true;
    if (fold.failMessage === null && msg !== null) {
      fold.failMessage = msg;
    }
  }
  if (outcome === 'PASS') {
    fold.passed = true;
  } else {
    if (outcome !== 'SKIP') {
      fold.failed = true;
      if (fold.failMessage === null && msg !== null) {
        fold.failMessage = msg;
      }
    }
    if (fold.worst === null || OUTCOME_RANK[outcome] > OUTCOME_RANK[fold.worst]) {
      fold.worst = outcome;
      fold.worstMessage = msg;
    } else if (fold.worstMessage === null && msg !== null) {
      fold.worstMessage = msg;
    }
  }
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

function finalizeFold(fold) {
  const tries = Math.max(1, Math.min(fold.attempts, MAX_ATTEMPTS));
  if (fold.passed) {
    const flaky = fold.failed;
    const finalTries = flaky ? Math.max(2, tries) : tries;
    return {
      testRef: fold.testRef,
      outcome: 'PASS',
      flaky,
      attempts: finalTries,
      durationMs: fold.durationMs,
      message: flaky ? fold.failMessage : null
    };
  }
  return {
    testRef: fold.testRef,
    outcome: fold.worst || 'SKIP',
    flaky: false,
    attempts: tries,
    durationMs: fold.durationMs,
    message: fold.worstMessage
  };
}

/**
 * One result per test_ref, in the order the refs came first. Several results share a ref when distinct tests do (the
 * invocations of a `.each` test, or tests that declare the same testRef); the server refuses a ref listed twice, and a
 * failing one is never hidden as a flaky PASS: the worst FAIL/ERROR wins, else PASS (flaky when one passed only on a
 * retry), else SKIP. Attempts and durations add up, as the JUnit and pytest adapters fold them.
 */
function combineResultsByRef(results) {
  const byRef = new Map();
  for (const r of results) {
    const list = byRef.get(r.testRef);
    if (list) {
      list.push(r);
    } else {
      byRef.set(r.testRef, [r]);
    }
  }
  const out = [];
  for (const [testRef, list] of byRef) {
    if (list.length === 1) {
      out.push(list[0]);
      continue;
    }
    let attempts = 0;
    let durationMs = null;
    let worst = null;
    let flaky = null;
    let passed = false;
    let skipMessage = null;
    for (const r of list) {
      attempts = Math.min(MAX_ATTEMPTS, attempts + r.attempts);
      if (typeof r.durationMs === 'number') {
        durationMs = durationMs === null ? r.durationMs : Math.min(Number.MAX_SAFE_INTEGER, durationMs + r.durationMs);
      }
      if (r.outcome === 'PASS') {
        passed = true;
        if (r.flaky && flaky === null) {
          flaky = r;
        }
      } else if (r.outcome === 'SKIP') {
        if (skipMessage === null && r.message) {
          skipMessage = r.message;
        }
      } else if (worst === null || OUTCOME_RANK[r.outcome] > OUTCOME_RANK[worst.outcome]) {
        worst = r;
      }
    }
    const tries = Math.max(1, attempts);
    if (worst !== null) {
      out.push({ testRef, outcome: worst.outcome, flaky: false, attempts: tries, durationMs, message: worst.message });
    } else if (passed) {
      out.push({
        testRef,
        outcome: 'PASS',
        flaky: flaky !== null,
        attempts: flaky !== null ? Math.max(2, tries) : tries,
        durationMs,
        message: flaky !== null ? flaky.message : null
      });
    } else {
      out.push({ testRef, outcome: 'SKIP', flaky: false, attempts: tries, durationMs, message: skipMessage });
    }
  }
  return out;
}

function formatHeaderLine(tool, toolVersion) {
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
  return JSON.stringify(obj);
}

function formatCaseLine(entry) {
  const caseKind = normalizeCaseKind(entry.caseKind != null ? entry.caseKind : entry.kind);
  const testRef = normalizeTestRef(entry.testRef != null ? entry.testRef : entry.key);
  const title = sanitizeQaSingleLine(entry.title, MAX_TITLE_CHARS) || sanitizeQaSingleLine(testRef, MAX_TITLE_CHARS);
  const purpose = sanitizeQaMultiLine(entry.purpose, MAX_PURPOSE_CHARS) || title;
  const obj = {
    format_version: FORMAT_VERSION,
    kind: 'case',
    case_kind: caseKind,
    test_ref: testRef,
    title,
    purpose
  };
  const preconditions = sanitizeQaMultiLine(entry.preconditions, MAX_PRECONDITIONS_CHARS);
  if (preconditions !== null) {
    obj.preconditions = preconditions;
  }
  const steps = sanitizeQaMultiLine(entry.steps, MAX_STEPS_CHARS);
  if (steps !== null) {
    obj.steps = steps;
  }
  const expectedResult = sanitizeQaMultiLine(entry.expectedResult, MAX_EXPECTED_RESULT_CHARS);
  if (expectedResult !== null) {
    obj.expected_result = expectedResult;
  }
  const priority = normalizePriority(entry.priority);
  if (priority !== null) {
    obj.priority = priority;
  }
  const fw = sanitizeFramework(entry.framework);
  if (fw !== null) {
    obj.framework = fw;
  }
  const relPath = sanitizePath(entry.path, entry.projectRoot);
  if (relPath !== null) {
    obj.path = relPath;
  }
  const tags = normalizeTags(entry.tags);
  if (tags.length > 0) {
    obj.tags = tags;
  }
  if (entry.disabled === true) {
    obj.disabled = true;
  }
  return JSON.stringify(obj);
}

function formatResultLine(entry) {
  const testRef = normalizeTestRef(entry.testRef != null ? entry.testRef : entry.key);
  const outcome = entry.outcome;
  if (!(outcome in OUTCOME_RANK)) {
    throw new Error(`invalid outcome: ${outcome}`);
  }
  const flaky = entry.flaky === true;
  if (flaky && outcome !== 'PASS') {
    throw new Error('flaky requires PASS outcome');
  }
  const attempts = Number.isInteger(entry.attempts) ? entry.attempts : (flaky ? 2 : 1);
  if (attempts < (flaky ? 2 : 1) || attempts > MAX_ATTEMPTS) {
    throw new Error(`attempts out of range: ${attempts}`);
  }
  const obj = {
    format_version: FORMAT_VERSION,
    kind: 'result',
    test_ref: testRef,
    outcome
  };
  if (flaky) {
    obj.flaky = true;
  }
  if (attempts !== 1) {
    obj.attempts = attempts;
  }
  if (typeof entry.durationMs === 'number' && Number.isFinite(entry.durationMs) && entry.durationMs >= 0) {
    obj.duration_ms = Math.round(entry.durationMs);
  }
  const msg = sanitizeMessage(entry.message);
  if (msg !== null) {
    obj.message = msg;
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
 * when it is blank, starts or ends with white space (which one program would cut and another keep, so that they would open two
 * files), holds a NUL or a character that changes the direction of text, is a UNC or device path, is relative to the current
 * directory of a drive, or names a Windows device or an alternate data stream (a colon outside the drive) in any segment.
 * The text is checked as given, before anything resolves it. Refused on every system, so a path names the same thing
 * everywhere. Links are looked at by the caller.
 */
function validateSafePath(rawPath, label, baseFolder) {
  const kind = label || 'path';
  if (typeof rawPath !== 'string' || rawPath.trim().length === 0) {
    throw new Error(`${kind} must not be blank`);
  }
  if (rawPath.includes('\0')) {
    throw new Error(`${kind} must not contain NUL character`);
  }
  if (rawPath !== rawPath.trim()) {
    throw new Error(`${kind} must not start or end with white space`);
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
  rejectLinksSteppedOutOf(path.isAbsolute(rawPath) ? rawPath : `${base}${path.sep}${rawPath}`, kind);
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
    onOpen();
    fs.writeFileSync(fd, text, 'utf8');
  });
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
    const name = formatErr && typeof formatErr.name === 'string' ? formatErr.name : 'unknown';
    return `[unformattable error: ${name}]`;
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

/** An error with the failure behind it as its `cause`, as the options of the Error constructor of a newer runtime set it. */
function errorCausedBy(cause, message) {
  return Object.defineProperty(new Error(message), 'cause', { value: cause, writable: true, enumerable: false, configurable: true });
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
 * The test_ref of a test from the name its runner gives it. Nobody declared that name as an identifier, so whatever it
 * holds, it never costs the output file of the whole run: line breaks and tabs become spaces, characters that a test_ref may
 * not hold are dropped, a ledger ID (e.g. `fix ACME-I-0001 regression`) is masked with a warning, and a name of more than
 * MAX_KEY_BYTES keeps its start and ends with `~` and the first 16 hex digits of the SHA-256 of the whole, so that two long
 * names stay two. Static discovery and every reporter come here, as the pytest adapter does with the same rules.
 */
function normalizeDerivedTestRef(raw, contextLabel) {
  let ref = visibleOrNull(cleanedSingleLine(raw == null ? '' : raw)) || UNNAMED_TEST;
  if (LEDGER_ID_TEST_RE.test(ref)) {
    ref = maskLedgerIds(ref);
    const label = contextLabel ? ` (${contextLabel})` : '';
    warn(`derived test_ref${label} contained a ledger ID; masked to '${ref}'. `
      + `Use veridgerCase({ testRef: '...' }) for a stable runner identifier.`);
  }
  if (Buffer.byteLength(ref, 'utf8') > MAX_KEY_BYTES) {
    const digest = `~${crypto.createHash('sha256').update(ref, 'utf8').digest('hex').slice(0, 16)}`;
    ref = `${stripEdges(clipUtf8(ref, MAX_KEY_BYTES - digest.length))}${digest}`;
  }
  return normalizeTestRef(ref);
}

const HOOK_SUFFIX = '#hook';

/**
 * The test_ref of the failure of the hooks of a suite or a file whose own test_ref `baseRef` (a normalized one) already
 * names a case: `baseRef#hook`, with the end of `baseRef` cut at a whole code point when the whole would pass
 * MAX_KEY_BYTES, so a long name never costs the output file.
 */
function hookTestRef(baseRef, contextLabel) {
  const budget = MAX_KEY_BYTES - Buffer.byteLength(HOOK_SUFFIX, 'utf8');
  return normalizeDerivedTestRef(`${clipUtf8(baseRef, budget)}${HOOK_SUFFIX}`, contextLabel);
}

function writeNdjsonAtomically(rawPath, lines) {
  const target = validateOutputPath(rawPath);
  const parent = path.dirname(target);
  rejectLinksAlongAncestors(parent);
  fs.mkdirSync(parent, { recursive: true });
  rejectLinksAlongAncestors(parent);
  rejectSymlinkOrDirectory(target);

  const unique = `${process.pid}-${crypto.randomUUID()}`;
  const tempPath = path.join(parent, `.veridger-adapter-${unique}.tmp`);
  const payload = lines.join('\n') + '\n';
  let tempCreated = false;
  try {
    writeNewFile(tempPath, payload, () => {
      tempCreated = true;
    });
    rejectSymlinkOrDirectory(target);
    fs.renameSync(tempPath, target);
    return target;
  } catch (err) {
    // the temporary file is never left behind; a failure of the cleanup is attached to the error that caused it
    if (tempCreated) {
      try {
        fs.unlinkSync(tempPath);
      } catch (cleanupErr) {
        if (!cleanupErr || cleanupErr.code !== 'ENOENT') {
          attachSuppressed(err, cleanupErr);
        }
      }
    }
    throw err;
  }
}

// ---------------------------------------------------------------------------------------------------------------------
// Test kind map: veridger-test-kinds.txt at the project root ('<glob> = <KIND>' per line, first match wins). The same rules
// as TestKindMap of the JUnit adapter and of the pytest adapter; all three are tested against
// adapters/contract/manifest-vectors.json.
const TEST_KIND_MAP_FILE = 'veridger-test-kinds.txt';
const TEST_KIND_FALLBACK = 'UNIT';
const TEST_KIND_MAP_MAX_BYTES = 65536;
const TEST_KIND_MAP_MAX_RULES = 1000;
const TEST_KIND_RE = /^[A-Z][A-Z0-9_]{0,31}$/;
const ANY_SEGMENTS = Symbol('anySegments');

/**
 * The segments of a glob: ANY_SEGMENTS for a `**`, else the characters (code points) of the segment.
 * @param {string} glob
 * @param {number} lineNo
 */
function compileKindGlob(glob, lineNo) {
  return glob.split('/').map((segment) => {
    if (segment === '**') {
      return ANY_SEGMENTS;
    }
    if (segment.includes('**')) {
      throw new Error(`line ${lineNo} uses '**' inside a segment; it stands for whole segments only`);
    }
    return Array.from(segment);
  });
}

/**
 * Whether `pattern` matches all of `items`, where its element `star` stands for any run of items, also an empty one, and any
 * other element for one item that `matchesOne` accepts. Only the last star is ever tried again (what an earlier one took is
 * enough for it), so the time is at most the product of the two lengths, however many stars follow each other.
 */
function matchesWithStar(pattern, items, star, matchesOne) {
  let p = 0;
  let i = 0;
  let afterStar = -1;
  let resumeAt = 0;
  while (i < items.length) {
    if (p < pattern.length && pattern[p] === star) {
      p++;
      afterStar = p;
      resumeAt = i;
    } else if (p < pattern.length && matchesOne(pattern[p], items[i])) {
      p++;
      i++;
    } else if (afterStar >= 0) {
      resumeAt++;
      p = afterStar;
      i = resumeAt;
    } else {
      return false;
    }
  }
  while (p < pattern.length && pattern[p] === star) {
    p++;
  }
  return p === pattern.length;
}

function matchesKindSegment(segment, name) {
  return matchesWithStar(segment, Array.from(name), '*', (wanted, ch) => wanted === '?' || wanted === ch);
}

/** Parses the text of a kind map; throws naming the first line that is not a rule. */
function parseTestKindMap(text) {
  let content = String(text);
  if (content.startsWith('\uFEFF')) {
    content = content.slice(1);
  }
  const rules = [];
  const lines = content.split(/\r\n|\r|\n/);
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].trim();
    if (line.length === 0 || line.startsWith('#')) {
      continue;
    }
    const equals = line.lastIndexOf('=');
    if (equals < 0) {
      throw new Error(`line ${i + 1} is not '<glob> = <KIND>'`);
    }
    const glob = line.slice(0, equals).trim();
    const kind = line.slice(equals + 1).trim();
    if (glob.length === 0) {
      throw new Error(`line ${i + 1} has no glob`);
    }
    if (!TEST_KIND_RE.test(kind)) {
      throw new Error(`line ${i + 1} names the kind '${kind}', which is not upper case letters, digits and '_' starting with a letter (at most 32)`);
    }
    if (glob.startsWith('/') || glob.endsWith('/') || glob.includes('//') || glob.includes('\\')) {
      throw new Error(`line ${i + 1} has the glob '${glob}', which is not a relative path with '/' between segments`);
    }
    if (rules.length === TEST_KIND_MAP_MAX_RULES) {
      throw new Error(`more than ${TEST_KIND_MAP_MAX_RULES} rules`);
    }
    rules.push({ glob, segments: compileKindGlob(glob, i + 1), kind });
  }
  return Object.freeze({
    rules,
    kindOf(relativePath) {
      if (relativePath == null) {
        return TEST_KIND_FALLBACK;
      }
      let normalized = String(relativePath).replace(/\\/g, '/');
      while (normalized.startsWith('./')) {
        normalized = normalized.slice(2);
      }
      const segments = normalized.length === 0 ? [] : normalized.split('/');
      for (const rule of rules) {
        if (matchesWithStar(rule.segments, segments, ANY_SEGMENTS, matchesKindSegment)) {
          return rule.kind;
        }
      }
      return TEST_KIND_FALLBACK;
    },
    resolve(declaredKind, relativePath) {
      const declared = strictText(declaredKind, 'case_kind');
      return declared === null ? this.kindOf(relativePath) : normalizeCaseKind(declared);
    }
  });
}

/**
 * The bytes of the plain file at `file`, at most `maxBytes`: every folder above it must be a plain folder, it is looked at
 * without following a link, then opened (with O_NOFOLLOW where the system has it), and the opened file must be the one looked
 * at (same device and inode). O_NOFOLLOW says nothing of the folders above the file and does not exist on every system, so the
 * folders and the file are looked at again while the file is open, before any of its bytes is given: a file or a folder swapped
 * for a link or another one since an earlier check is refused. A missing file throws an error whose code is ENOENT.
 */
function readPlainFileSync(file, maxBytes) {
  const target = path.resolve(file);
  const folder = path.dirname(target);
  rejectLinksAlongAncestors(folder);
  const before = fs.lstatSync(target, { bigint: true });
  if (before.isSymbolicLink() || !before.isFile()) {
    throw new Error('not a regular file');
  }
  if (before.size > BigInt(maxBytes)) {
    throw new Error(`larger than ${maxBytes} bytes`);
  }
  return withDescriptor(fs.openSync(target, fs.constants.O_RDONLY | (fs.constants.O_NOFOLLOW || 0)), (fd) => {
    const opened = fs.fstatSync(fd, { bigint: true });
    rejectLinksAlongAncestors(folder);
    const after = lstatOrNull(target);
    if (!opened.isFile() || !isSameFile(opened, before) || after === null || !isSameFile(opened, after)) {
      throw new Error('changed while it was read');
    }
    const buffer = Buffer.alloc(maxBytes + 1);
    let length = 0;
    for (;;) {
      const read = fs.readSync(fd, buffer, length, buffer.length - length, length);
      if (read === 0 || length + read >= buffer.length) {
        length += read;
        break;
      }
      length += read;
    }
    if (length > maxBytes) {
      throw new Error(`larger than ${maxBytes} bytes`);
    }
    return buffer.subarray(0, length);
  });
}

function isSameFile(one, other) {
  return !other.isSymbolicLink() && one.dev === other.dev && one.ino === other.ino;
}

/**
 * Reads veridger-test-kinds.txt at projectRoot, which is checked as a path that a person gave, without following a link in it
 * or above it; throws when the file is missing or invalid.
 */
function loadTestKindMap(projectRoot) {
  const file = path.join(validateSafePath(projectRoot, 'project root'), TEST_KIND_MAP_FILE);
  let bytes;
  try {
    bytes = readPlainFileSync(file, TEST_KIND_MAP_MAX_BYTES);
  } catch (e) {
    if (e && e.code === 'ENOENT') {
      throw errorCausedBy(e, `the test kind map ${file} is missing: create it with one '<glob> = <KIND>' rule per line (for example '**/src/integrationTest/** = INT')`);
    }
    throw errorCausedBy(e, `the test kind map ${file}: ${e && e.message}`);
  }
  let text;
  try {
    text = new TextDecoder('utf-8', { fatal: true }).decode(bytes);
  } catch (notUtf8) {
    throw errorCausedBy(notUtf8, `the test kind map ${file} is not UTF-8 text`);
  }
  try {
    return parseTestKindMap(text);
  } catch (e) {
    throw errorCausedBy(e, `the test kind map ${file}: ${e.message}`);
  }
}

/**
 * Adds a case to `cases` (a Map by test_ref). A test_ref that is seen again keeps its first entry: it turns disabled when the new
 * one is, and it takes the tags of the new one.
 */
function recordCase(cases, entry, framework) {
  const existing = cases.get(entry.testRef);
  if (!existing) {
    if (cases.size >= MAX_CASES) {
      throw new Error(`test case count exceeds limit ${MAX_CASES}`);
    }
    cases.set(entry.testRef, {
      caseKind: entry.caseKind,
      testRef: entry.testRef,
      title: entry.title,
      purpose: entry.purpose,
      preconditions: entry.preconditions,
      steps: entry.steps,
      expectedResult: entry.expectedResult,
      priority: entry.priority,
      framework,
      path: entry.path,
      tags: entry.tags,
      disabled: entry.disabled
    });
    return;
  }
  if (entry.disabled && !existing.disabled) {
    existing.disabled = true;
  }
  if (Array.isArray(entry.tags) && entry.tags.length > 0) {
    existing.tags = normalizeTags([...(existing.tags || []), ...entry.tags]);
  }
}

/** Writes the manifest of `cases` to `manifestOut` and the folded `results` to `resultsOut`; an absent path writes nothing. */
function writeOutputs({ toolName, toolVersion, manifestOut, resultsOut, cases, results }) {
  const header = formatHeaderLine(toolName, toolVersion);
  if (manifestOut) {
    const lines = [header];
    for (const entry of cases.values()) {
      lines.push(formatCaseLine(entry));
    }
    writeNdjsonAtomically(manifestOut, lines);
  }
  if (resultsOut) {
    const lines = [header];
    for (const res of combineResultsByRef(results)) {
      lines.push(formatResultLine(res));
    }
    writeNdjsonAtomically(resultsOut, lines);
  }
}

module.exports = {
  FORMAT_VERSION,
  DEFAULT_TOOL_VERSION,
  MAX_KEY_BYTES,
  MAX_TOOL_CHARS,
  MAX_FRAMEWORK_CHARS,
  MAX_TITLE_CHARS,
  MAX_PURPOSE_CHARS,
  MAX_PRECONDITIONS_CHARS,
  MAX_STEPS_CHARS,
  MAX_EXPECTED_RESULT_CHARS,
  MAX_PATH_CHARS,
  MAX_TAG_COUNT,
  MAX_TAGS_JOINED_CHARS,
  MAX_MESSAGE_CHARS,
  MAX_ATTEMPTS,
  MAX_CASES,
  normalizeTestRef,
  normalizeDerivedTestRef,
  hookTestRef,
  normalizeCaseKind,
  combineResultsByRef,
  normalizePriority,
  maskLedgerIds,
  warn,
  strictText,
  sanitizeQaSingleLine,
  sanitizeQaMultiLine,
  sanitizeFreeText,
  sanitizeFramework,
  sanitizePath,
  sanitizeMessage,
  errorText,
  errorCausedBy,
  normalizeTags,
  declaredTags,
  createFold,
  addAttemptToFold,
  finalizeFold,
  formatHeaderLine,
  formatCaseLine,
  formatResultLine,
  validateSafePath,
  rejectLinksAlongPath,
  validateOutputPath,
  isInsideFolder,
  readPlainFileSync,
  writeNdjsonAtomically,
  recordCase,
  writeOutputs,
  TEST_KIND_MAP_FILE,
  TEST_KIND_FALLBACK,
  parseTestKindMap,
  loadTestKindMap
};
