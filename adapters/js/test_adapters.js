// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const assert = require('node:assert');
const childProcess = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const url = require('node:url');
const util = require('node:util');

const manifest = require('./veridger-manifest.js');
const VeridgerJestReporter = require('./veridger-jest-reporter.js');
const VeridgerVitestReporter = require('./veridger-vitest-reporter.js');
const discover = require('./veridger-js-discover.js');
const { callSdk } = require('./sdk-calls.js');
const nodeReporter = require('./veridger-node-reporter.js');
const { writeRun } = require('./veridger-run-recorder.js');
const { SDK_VERSION, veridgerCase, veridgerKind } = require('./veridger-sdk.js');

veridgerKind('UNIT');

const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'veridger-js-adapter-test-'));
test.after(() => fs.rmSync(tmpRoot, { recursive: true, force: true }));

// The settings of the run that this file belongs to are not those of the runs that its tests start.
for (const name of Object.keys(process.env)) {
  if (name.startsWith('VERIDGER_')) {
    delete process.env[name];
  }
}

// the version of the build (gradle.properties), which the release raises: the adapter and its SDK name the same one
const BUILD_VERSION = /^version=(\S+)$/m.exec(
  fs.readFileSync(path.join(__dirname, '..', '..', 'gradle.properties'), 'utf8'))[1];

/**
 * The contract vectors that the Java and Python producers and the server share.
 * @type {{caseIds: {valid: Object[], invalid: Object[], invalidValues: Object[]}, kinds: {valid: string[], invalid: string[]},
 *   sources: {js: Object[], refused: {js: {why: string, files: Object[], mentions: string[]}[]}},
 *   names: {cases: Object[]}, paths: {cases: Object[]},
 *   messages: {cases: Object[]}, results: {combinations: Object[], tests: Object[]},
 *   givenPaths: {accepted: string[], refused: string[]},
 *   linkedCases: {accepted: {name: string, groups: Object[]}[]},
 *   suites: {valid: string[], invalid: (string|Object)[], blank: string[]},
 *   switchedOff: {tests: {name: string, disabled: boolean, outcome: string, resultLine: boolean}[]}, limits: Object}}
 */
const VECTORS = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'contract', 'manifest-vectors.json'), 'utf8'));

const HEADER = manifest.formatHeaderLine({ tool: 'test', suite: 'jest' });

/**
 * A project folder under the temporary root.
 * @returns {string}
 */
function newProject(name) {
  const dir = path.join(tmpRoot, name);
  fs.mkdirSync(dir, { recursive: true });
  return dir;
}

/** Writes a file below `root` with its folders; answers its path. */
function writeFile(root, relPath, content) {
  const file = path.join(root, relPath);
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, Array.isArray(content) ? content.join('\n') : content, 'utf8');
  return file;
}

/** The names of what is in a folder. */
function namesIn(dir) {
  return fs.readdirSync(dir, { withFileTypes: true }).map((entry) => entry.name);
}

/** The text of a text value of the vectors. */
function expandVector(value) {
  if (value === null || typeof value === 'string') {
    return value;
  }
  return `${value.before || ''}${value.repeat.repeat(value.count)}${value.then || ''}`;
}

/** A test case number of the kind UNIT. */
function caseNo(number) {
  return `SHOP-TC-UNIT-${String(number).padStart(4, '0')}`;
}

/**
 * Requires `action` to refuse every text of `refusals` with an error that its pattern matches.
 * @param {[string, RegExp][]} refusals
 * @param {(given: string) => unknown} action
 */
function assertRefusals(refusals, action) {
  for (const [given, expected] of refusals) {
    assert.throws(() => action(given), expected, JSON.stringify(given));
  }
}

function readNdjson(filePath) {
  const raw = fs.readFileSync(filePath, 'utf8');
  assert.strictEqual(raw.endsWith('\n'), true, 'NDJSON must end with LF');
  assert.strictEqual(raw.includes('\r\n'), false, 'NDJSON must use LF only');
  return raw.trim().split('\n').map((line) => JSON.parse(line));
}

/** Links `link` to the folder `target`: a symbolic link, or a junction where the user may make no symbolic link. */
function linkFolder(target, link) {
  try {
    fs.symlinkSync(target, link, 'dir');
  } catch (err) {
    if (!err || (err.code !== 'EPERM' && err.code !== 'EACCES' && err.code !== 'ENOTSUP')) {
      throw err;
    }
    fs.symlinkSync(target, link, 'junction');
  }
}

/** Runs `action` while fs[name] is `replacement(original)`; the original is back whatever happens. */
function withFs(name, replacement, action) {
  const original = fs[name];
  fs[name] = replacement(original);
  try {
    return action();
  } finally {
    fs[name] = original;
  }
}

/** Runs `action`; answers its result, what it said on the error stream and the exit code it left for the process. */
function observed(action) {
  const originalWrite = process.stderr.write;
  const originalCode = process.exitCode;
  let said = '';
  process.stderr.write = (chunk) => {
    said += chunk;
    return true;
  };
  process.exitCode = undefined;
  try {
    const result = action();
    return { result, said, exitCode: process.exitCode };
  } finally {
    process.stderr.write = originalWrite;
    process.exitCode = originalCode;
  }
}

/**
 * The tests that static discovery finds in one source file of its own project, which declares the kind UNIT.
 * @returns {Object[]}
 */
function testsOfSource(name, source, framework = 'jest', fileName = 'probe.test.ts') {
  const root = newProject(name);
  const file = writeFile(root, `src/${fileName}`, `veridgerKind('UNIT');\n${source}`);
  return discover.discoverFiles([file], { projectRoot: root, framework })
    .map((found) => ({ ...found, title: found.name.slice(`src/${fileName} > `.length) }));
}

/** The titles of the tests in one source, joined with ' > '. */
function titlesOfSource(...args) {
  return testsOfSource(...args).map((found) => found.title);
}

/**
 * Runs `report({ manifestOut, resultsOut, projectRoot })`, which drives a reporter; answers what it wrote (the header, the tests
 * by name, the results by number; null for a file that is not there), what it said and the exit code it left.
 */
function reported(root, report) {
  const manifestOut = path.join(root, 'out', 'm.ndjson');
  const resultsOut = path.join(root, 'out', 'r.ndjson');
  for (const file of [manifestOut, resultsOut]) {
    fs.rmSync(file, { force: true });
  }
  const { said, exitCode, result } = observed(() => report({ manifestOut, resultsOut, projectRoot: root }));
  const tests = fs.existsSync(manifestOut) ? readNdjson(manifestOut) : null;
  const results = fs.existsSync(resultsOut) ? readNdjson(resultsOut) : null;
  return {
    said,
    exitCode,
    reporter: result,
    header: tests && tests[0],
    tests: tests && new Map(tests.slice(1).map((row) => [row.name, row])),
    results: results && new Map(results.slice(1).map((row) => [row.case_id, row]))
  };
}

/**
 * Runs the files with node:test and none of the adapters; answers what its own events say of every test and suite: the name of its
 * file, its titles, whether a test stands in it, and whether it is marked as skipped or to be done. An empty text is no mark.
 */
function rawNodeTests(root, files, { args = [], env = {} } = {}) {
  const reporter = writeFile(root, 'raw-events.mjs', ['export default async function* raw(events) {', '  for await (const { type, data } of events) {',
    "    if (['test:start', 'test:pass', 'test:fail'].includes(type)) {", '      const { file, name, nesting, skip, todo } = data;',
    '      yield `${JSON.stringify({ type, file, name, nesting, skip, todo })}\\n`;', '    }', '  }', '}']);
  const out = path.join(root, 'raw-events.ndjson');
  const run = childProcess.spawnSync(process.execPath,
    [...args, `--test-reporter=${url.pathToFileURL(reporter).href}`, `--test-reporter-destination=${out}`, ...files],
    { cwd: root, encoding: 'utf8', env: { ...process.env, NODE_TEST_CONTEXT: undefined, ...env } });
  assert.strictEqual(run.status, 0, run.stdout + run.stderr);
  const openOf = new Map();
  const tests = [];
  for (const { type, file, name, nesting, skip, todo } of readNdjson(out)) {
    const open = openOf.get(file) || [];
    openOf.set(file, open);
    if (type === 'test:start') {
      open.length = nesting;
      if (nesting > 0) {
        open[nesting - 1].hasTests = true;
      }
      const entry = { file: path.basename(String(file)), titles: [...open.map((around) => around.titles[around.titles.length - 1]), name], hasTests: false };
      open.push(entry);
      tests.push(entry);
    } else {
      open[nesting].isMarked = [skip, todo].some((mark) => mark !== undefined && mark !== '');
    }
  }
  return tests;
}

/** A test result of Jest from its titles, the last one the title of the test. */
function jestResult(titles, status, more) {
  return {
    fullName: titles.join(' '), ancestorTitles: titles.slice(0, -1), title: titles[titles.length - 1], status,
    failureMessages: [], ...more
  };
}

/** What the Jest reporter makes of the files `[path, tests, more]`. */
function runJest(root, files, options, runResults) {
  return reported(root, (settings) => {
    const reporter = new VeridgerJestReporter({ rootDir: root }, { ...settings, ...options });
    reporter.onRunStart();
    for (const [testFilePath, testResults, more] of files) {
      reporter.onTestFileResult(null, { testFilePath, testResults, ...more });
    }
    reporter.onRunComplete(new Set(), runResults);
    return reporter;
  });
}

/** What the Vitest reporter makes of the modules of a run. */
function runVitest(root, modules, unhandled = [], reason = 'passed') {
  return reported(root, (settings) => {
    const reporter = new VeridgerVitestReporter({ ...settings, projectRoot: undefined });
    reporter.onInit({ config: { root } });
    reporter.onTestRunEnd(Object.freeze(modules), Object.freeze(unhandled), reason);
    return reporter;
  });
}

/** The last of the counts with which every version of node:test ends a run. */
const NODE_RUN_END = { type: 'test:diagnostic', data: { nesting: 0, message: 'duration_ms 12.5' } };

/** The tests by name and the results by number that the node:test reporter collects from the events of a run and its `ending`. */
function runNodeEvents(root, events, ending = [NODE_RUN_END]) {
  const { result: recorder, said } = observed(() => nodeReporter.collectNodeTestEvents([...events, ...ending], { projectRoot: root }));
  return { said, tests: new Map(recorder.tests.map((found) => [found.name, found])), results: new Map(recorder.results) };
}

function nodeEvent(type, file, nesting, name, more) {
  return { type: `test:${type}`, data: { name, nesting, file, ...more } };
}

/**
 * The children of a Vitest module or suite as a `TestCollection`: generator methods over the direct children
 * (`tests`, `suites`) and over every level below (`allTests`, `allSuites`), with an optional state filter.
 */
function vitestCollection(items) {
  return {
    size: items.length,
    *[Symbol.iterator]() {
      yield* items;
    },
    *tests(state) {
      for (const item of items) {
        if (item.type === 'test' && (!state || item.result().state === state)) {
          yield item;
        }
      }
    },
    *suites() {
      for (const item of items) {
        if (item.type === 'suite') {
          yield item;
        }
      }
    },
    *allTests(state) {
      for (const item of items) {
        if (item.type === 'suite') {
          yield* item.children.allTests(state);
        } else if (!state || item.result().state === state) {
          yield item;
        }
      }
    },
    *allSuites() {
      for (const item of items) {
        if (item.type === 'suite') {
          yield item;
          yield* item.children.allSuites();
        }
      }
    }
  };
}

function vitestChildren(specs, parent, mod) {
  return specs.map((spec) => {
    const name = spec.suite !== undefined ? spec.suite : spec.test;
    const fullName = parent.type === 'module' ? name : `${parent.fullName} > ${name}`;
    const options = { mode: spec.mode || 'run', each: Boolean(spec.each), concurrent: false, shuffle: false, retry: 0, repeats: 0 };
    if (spec.suite !== undefined) {
      const suite = {
        type: 'suite', name, fullName, parent, module: mod, options, errors: () => spec.errors || [], state: () => spec.state || 'passed'
      };
      suite.children = vitestCollection(vitestChildren(spec.children || [], suite, mod));
      return suite;
    }
    const ran = spec.state !== 'skipped' && spec.state !== 'pending';
    return {
      type: 'test',
      name,
      fullName,
      parent,
      module: mod,
      options,
      meta: () => spec.meta || {},
      result: () => (spec.state === 'skipped'
        ? { state: 'skipped', note: spec.note, errors: undefined }
        : { state: spec.state, errors: spec.errors }),
      // Vitest gives no diagnostic for a test that did not run
      diagnostic: () => (ran
        ? { slow: false, heap: undefined, duration: spec.duration || 1, startTime: 0, retryCount: spec.retryCount || 0,
          repeatCount: 0, flaky: spec.retryCount > 0 }
        : undefined)
    };
  });
}

/**
 * A test module as Vitest 4 and 5 hand it to `onTestRunEnd`: TestModule, TestSuite and TestCase objects linked both ways
 * (`parent`, `module`), whose children are TestCollections, with `result()`, `diagnostic()`, `meta()` and `errors()`
 * methods and a `fullName` joined with ' > '. `relativeModuleId` is there only when it is given.
 */
function vitestModule({ moduleId, relativeModuleId, errors, state, children, duration }) {
  const mod = {
    type: 'module', moduleId, errors: () => errors || [], state: () => state || 'passed',
    diagnostic: () => ({ duration: duration ?? 1 })
  };
  mod.module = mod;
  if (relativeModuleId !== undefined) {
    mod.relativeModuleId = relativeModuleId;
  }
  mod.children = vitestCollection(vitestChildren(children, mod, mod));
  return mod;
}

/** Loads a test file whose runner gives `describe`, `test` and `it` as globals; answers the titles of its tests, one per row. */
function runWithGlobals(file) {
  const found = [];
  const suites = [];
  const declare = (title) => found.push([...suites, title]);
  declare.each = (rows) => (title) => rows.forEach((row) => declare(util.format(title, row)));
  const globals = {
    test: declare,
    it: declare,
    describe: (title, body) => {
      suites.push(title);
      body();
      suites.pop();
    }
  };
  Object.assign(globalThis, globals);
  try {
    require(file);
  } finally {
    Object.keys(globals).forEach((name) => delete globalThis[name]);
  }
  return found;
}

/** Writes the files of an entry of the vectors with an SDK beside each; answers their paths. */
function writeVectorFiles(root, entry) {
  return entry.files.map(({ path: relPath, source }) => {
    const file = writeFile(root, relPath, source);
    writeFile(path.dirname(file), 'veridger-sdk.js',
      `module.exports = require(${JSON.stringify(path.join(__dirname, 'veridger-sdk.js'))});\n`);
    return file;
  });
}

test('the SDK takes the numbers and the kinds of the contract, gives the callback back as it is and refuses everything else', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6814', () => {
  assert.strictEqual(SDK_VERSION, BUILD_VERSION);
  assert.strictEqual(manifest.DEFAULT_TOOL_VERSION, BUILD_VERSION);
  const fn = (x) => x * 2;
  for (const { name, ids } of VECTORS.caseIds.valid) {
    assert.strictEqual(callSdk('veridgerCase', ids, fn), fn, name);
    assert.deepStrictEqual(manifest.checkCaseIds(ids), ids, name);
  }
  assert.strictEqual(callSdk('veridgerCase', caseNo(1), fn), fn);
  const frozen = Object.freeze(() => 'ok');
  assert.strictEqual(callSdk('veridgerCase', caseNo(1), frozen), frozen, 'nothing is written to the callback');
  for (const { why, ids } of VECTORS.caseIds.invalid) {
    assert.throws(() => callSdk('veridgerCase', ids, fn), TypeError, why);
  }
  for (const { why, value } of VECTORS.caseIds.invalidValues) {
    assert.throws(() => callSdk('veridgerCase', value, fn), /SHOP-TC-UNIT-0001/, why);
  }
  const many = Array.from({ length: 201 }, (_, number) => caseNo(number + 1));
  assert.strictEqual(callSdk('veridgerCase', many, fn), fn);
  assert.deepStrictEqual(manifest.checkCaseIds(many), many);
  assert.throws(() => callSdk('veridgerCase', caseNo(1), 'not-a-fn'), /callback function/);
  assert.throws(() => callSdk('veridgerCase', caseNo(1)), /callback function/);

  for (const kind of VECTORS.kinds.valid) {
    assert.strictEqual(manifest.checkKind(kind), kind);
    assert.strictEqual(callSdk('veridgerKind', kind), undefined);
  }
  for (const kind of [...VECTORS.kinds.invalid, null, undefined, 1, ['UNIT']]) {
    assert.throws(() => callSdk('veridgerKind', kind), TypeError, String(kind));
  }
}));

test('names, paths, messages, suites and limits follow the contract vectors', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6815', () => {
  for (const { name, input, expect } of VECTORS.names.cases) {
    assert.strictEqual(manifest.displayName(expandVector(input)), expandVector(expect), name);
  }
  for (const { name, input, expect } of VECTORS.paths.cases) {
    assert.strictEqual(manifest.sanitizePath(expandVector(input)), expandVector(expect), name);
  }
  for (const { name, input, expect } of VECTORS.messages.cases) {
    assert.strictEqual(manifest.sanitizeMessage(expandVector(input)), expandVector(expect), name);
  }
  for (const suite of VECTORS.suites.valid) {
    assert.strictEqual(manifest.settingName(suite, 'suite'), suite);
  }
  for (const suite of VECTORS.suites.invalid) {
    assert.throws(() => manifest.settingName(expandVector(suite), 'suite'), /invalid suite name/);
  }
  for (const blank of VECTORS.suites.blank) {
    assert.strictEqual(manifest.settingName(blank, 'suite'), null);
  }
  const { limits } = VECTORS;
  assert.deepStrictEqual({
    formatVersion: manifest.FORMAT_VERSION,
    maxNameBytes: manifest.MAX_NAME_BYTES,
    maxToolChars: manifest.MAX_TOOL_CHARS,
    maxPathChars: manifest.MAX_PATH_CHARS,
    maxFrameworkChars: manifest.MAX_FRAMEWORK_CHARS,
    maxSuiteChars: manifest.MAX_SUITE_CHARS,
    maxMessageChars: manifest.MAX_MESSAGE_CHARS,
    maxPartMessageChars: manifest.MAX_PART_MESSAGE_CHARS,
    maxLineBytes: manifest.MAX_LINE_BYTES
  }, limits);
  assert.notStrictEqual(manifest.displayName('k'.repeat(600)), manifest.displayName('k'.repeat(601)), 'two long names stay two');
  assert.strictEqual(manifest.sanitizeFramework('f'.repeat(limits.maxFrameworkChars)).length, limits.maxFrameworkChars);
  assert.throws(() => manifest.sanitizeFramework('f'.repeat(limits.maxFrameworkChars + 1)), /invalid framework/);

  const collect = ({ groups }) => {
    const collection = new manifest.TestCollection();
    let count = 0;
    for (const { tests, caseIdsEach } of groups) {
      for (let index = 0; index < tests; index++) {
        const caseIds = Array.from({ length: caseIdsEach }, () => caseNo(++count));
        collection.add({ name: `test ${collection.tests.length}`, kind: 'UNIT', caseIds, framework: 'jest', path: 'a.js', disabled: false });
      }
    }
    return collection;
  };
  for (const entry of VECTORS.linkedCases.accepted) {
    assert.doesNotThrow(() => collect(entry).requireNoProblems(true), entry.name);
  }
}));

test('a problem that stops the results as well is never turned into one of the kind alone', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6816', () => {
  for (const ofKinds of [[false, true], [true, false]]) {
    const collection = new manifest.TestCollection();
    ofKinds.forEach((ofKind) => collection.addProblem('same text', ofKind));
    assert.throws(() => collection.requireNoProblems(false), /same text/);
  }
  const ofKind = new manifest.TestCollection();
  ofKind.addProblem('same text', true);
  assert.doesNotThrow(() => ofKind.requireNoProblems(false));
}));

test('the runs of one test become one result as the contract vectors say, and a row that passes hides no failure', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6817', () => {
  const runOf = ({ part, attempts }) => {
    const fold = manifest.createFold();
    attempts.forEach(({ duration_ms: durationMs, ...attempt }) => manifest.addAttemptToFold(fold, { ...attempt, durationMs }));
    return { part, ...manifest.finalizeFold(fold) };
  };
  const lineOf = (runs) => JSON.parse(manifest.formatResultLine(caseNo(1), manifest.resultOfRuns(runs.map(runOf))));
  const { combinations, tests } = VECTORS.results;
  assert.strictEqual(combinations.length, 15, 'every set of outcomes');
  for (const { outcomes, expect } of combinations) {
    for (const order of [outcomes, [...outcomes].reverse()]) {
      const line = lineOf(order.map((outcome, index) => ({ part: `row ${index}`, attempts: [{ outcome }] })));
      assert.strictEqual(line.outcome, expect, order.join());
      assert.strictEqual(line.flaky, undefined, order.join());
      assert.strictEqual(line.part_count, order.length > 1 ? order.length : undefined);
    }
  }
  // a runner that folds the failure before a pass into it says the same as one that gives both
  const folded = (attempts) => attempts.flatMap((attempt, index) => {
    const before = attempts[index - 1];
    const isFolded = (one, next) => one !== undefined && next !== undefined && one.outcome === 'FAIL' && next.outcome === 'PASS';
    if (isFolded(attempt, attempts[index + 1])) {
      return [];
    }
    return isFolded(before, attempt) ? [{ ...attempt, flaky: true, attempts: 2, message: before.message,
      duration_ms: before.duration_ms === undefined ? attempt.duration_ms : before.duration_ms + attempt.duration_ms }] : [attempt];
  });
  for (const { name, runs, expect } of tests) {
    const line = { format_version: 3, kind: 'result', case_id: caseNo(1), ...expect };
    assert.deepStrictEqual(lineOf(runs), line, name);
    assert.deepStrictEqual(lineOf(runs.map((run) => ({ ...run, attempts: folded(run.attempts) }))), line, `${name}, folded`);
  }

  // every part is listed, the failed ones first
  const many = Array.from({ length: 450 }, (_, index) => ({
    part: `row ${index}`, attempts: [{ outcome: index >= 400 ? 'FAIL' : 'PASS' }]
  }));
  const line = lineOf(many);
  assert.strictEqual(line.part_count, 450);
  assert.strictEqual(line.parts.length, 450);
  assert.deepStrictEqual(line.parts.slice(0, 50).map((part) => part.name), many.slice(400).map((run) => run.part));
  assert.strictEqual(line.parts[50].name, 'row 0');
  assert.strictEqual(line.attempts, 450);

  // parts with the longest texts are listed as long as the server takes the line, and the count tells that others are left out
  const widest = Array.from({ length: 900 }, (_, index) => ({
    part: `${index}${'"'.repeat(505)}`, attempts: [{ outcome: 'FAIL', message: '\u{1F600}'.repeat(3000) }]
  }));
  const text = manifest.formatResultLine(caseNo(1), manifest.resultOfRuns(widest.map(runOf)));
  const bytes = Buffer.byteLength(text, 'utf8');
  assert.ok(bytes <= manifest.MAX_LINE_BYTES && bytes > manifest.MAX_LINE_BYTES - 8 * 1024, String(bytes));
  assert.strictEqual(JSON.parse(text).part_count, 900);
  assert.strictEqual(Array.from(JSON.parse(text).parts[0].message).length, manifest.MAX_PART_MESSAGE_CHARS);
  assert.throws(() => manifest.addAttemptToFold(manifest.createFold(), { outcome: 'passed' }), /invalid outcome/);
  assert.throws(() => manifest.addAttemptToFold(manifest.createFold(), { outcome: 'toString' }), /invalid outcome/);
  // only a pass has failures before it folded into it
  for (const outcome of [manifest.Outcome.SKIP, manifest.Outcome.FAIL, manifest.Outcome.ERROR]) {
    const result = runOf({ part: 'p', attempts: [{ outcome, flaky: true, message: 'why' }] });
    assert.deepStrictEqual([result.outcome, result.flaky, result.message], [outcome, false, 'why']);
  }
}));

test('whatever is thrown has a text, and a message keeps nothing of the sequences of a terminal', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8116', () => {
  const failing = () => { throw new Error('boom'); };
  const unreadable = new Proxy({}, { get: failing, ownKeys: failing, getPrototypeOf: failing });
  assert.strictEqual(manifest.errorText(Object.defineProperty({ code: 'E_READ' }, 'message', { get: failing })), 'E_READ');
  assert.strictEqual(manifest.errorText({ get message() { return failing(); } }), 'Error while describing the error');
  assert.strictEqual(manifest.errorText(unreadable), 'Error while describing the error');
  assert.strictEqual(manifest.errorText({ toJSON() { throw unreadable; } }), 'Error while describing the error');
  assert.strictEqual(manifest.errorText(Object.assign(() => {}, { toString: failing })), 'Error while describing the error');
  assert.strictEqual(manifest.errorText({}, 'nothing said'), 'nothing said');
  assert.strictEqual(manifest.errorText(null), 'null');
  assert.strictEqual(manifest.sanitizeMessage(unreadable), 'Error while describing the error');

  for (const [message, expected] of [
    ['\u001B]8;;https://example.org\u0007click\u001B]8;;\u0007 here', 'click here'],
    ['\u001B]8;;https://example.org\u001B\\click\u001B]8;;\u001B\\ here', 'click here'],
    ['\u001B]0;a title\u0007\u001B[1;31mred\u001B[0m', 'red']
  ]) {
    assert.strictEqual(manifest.sanitizeMessage(message), expected);
  }
}));

test('one name stands for tests of one kind, and a kind that was refused is told once', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8117', () => {
  const entry = { name: 'a.test.js > t', caseIds: [caseNo(1)], framework: 'jest', path: 'a.test.js', disabled: false };
  const collect = (...kinds) => {
    const collection = new manifest.TestCollection();
    kinds.forEach((kind) => collection.add({ ...entry, kind }));
    return () => collection.requireNoProblems(true);
  };
  assert.doesNotThrow(collect('UNIT', 'UNIT'));
  assert.doesNotThrow(collect(undefined));
  assert.throws(collect('UNIT', 'INT'), /two tests of the kinds UNIT and INT have the name a\.test\.js > t/);
  assert.throws(collect('INT'), /the number SHOP-TC-UNIT-0001 is of the kind UNIT, but the file declares the kind INT/);
}));

test('a path that leads to another computer, a device, a stream or through a link is refused when a manifest is written, a source is read and files are discovered', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6818', () => {
  assert.throws(() => manifest.validateOutputPath(''));
  assert.throws(() => manifest.validateOutputPath('\\\\host\\share\\out.ndjson'));
  assert.throws(() => manifest.validateOutputPath('\\/host/share/out.ndjson'));
  assert.throws(() => manifest.validateOutputPath('/\\host/share/out.ndjson'));
  assert.throws(() => manifest.validateOutputPath('//host/share/out.ndjson'));
  assert.throws(() => manifest.validateOutputPath('\\\\?\\C:\\out.ndjson'));
  assert.throws(() => manifest.validateOutputPath('C:rel.ndjson'));
  assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'NUL')));
  assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'NUL .ndjson')));
  assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'CON .txt')));
  assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'LPT1.')));
  assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'COM1.ndjson')));
  for (const name of ['CONIN$', 'conout$.ndjson', 'COM0', 'lpt0.txt', 'COM\u00B9.ndjson', 'LPT\u00B3', 'NUL:stream',
    'out.ndjson:hidden', 'out.ndjson:$DATA', path.join('dir:stream', 'out.ndjson')]) {
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, name)), undefined, name);
  }
  for (const prefixed of ['\\??\\C:\\out.ndjson', '/??/UNC/host/share/out.ndjson']) {
    assert.throws(() => manifest.validateOutputPath(prefixed), /UNC and device/, prefixed);
  }
  assert.strictEqual(path.basename(manifest.validateOutputPath(path.join(tmpRoot, 'COM10.ndjson'))), 'COM10.ndjson');
  assert.strictEqual(path.basename(manifest.validateOutputPath(path.join(tmpRoot, 'CONINx.ndjson'))), 'CONINx.ndjson');

  // a file read is the file looked at: a link, a folder and a file over the limit are refused, a missing file is ENOENT
  const plainFile = writeFile(tmpRoot, 'plain.txt', 'abc');
  assert.strictEqual(new TextDecoder().decode(manifest.readPlainFileSync(plainFile, 3)), 'abc');
  assert.throws(() => manifest.readPlainFileSync(plainFile, 2), /larger than 2 bytes/);
  assert.throws(() => manifest.readPlainFileSync(tmpRoot, 10), /not a regular file/);
  assert.throws(() => manifest.readPlainFileSync(path.join(tmpRoot, 'missing.txt'), 10), (err) => err.code === 'ENOENT');
  let hasGrown = false;
  withFs('readSync', (read) => (...args) => {
    if (!hasGrown) {
      hasGrown = true;
      fs.writeFileSync(plainFile, 'abcdef');
    }
    return read(...args);
  }, () => assert.throws(() => manifest.readPlainFileSync(plainFile, 10), /changed while it was read/));
  assert.strictEqual(new TextDecoder().decode(manifest.readPlainFileSync(plainFile, 10)), 'abcdef');

  const realDir = path.join(tmpRoot, 'real-dir');
  const nestedReal = path.join(realDir, 'sub');
  writeFile(nestedReal, 'secret.test.js', "veridgerKind('UNIT');\ntest('leaked', () => {});\n");
  const linkDir = path.join(tmpRoot, 'junction-dir');
  linkFolder(realDir, linkDir);
  assert.throws(() => manifest.writeNdjsonAtomically(path.join(linkDir, 'escape.ndjson'), [HEADER]));
  assert.throws(() => manifest.writeNdjsonAtomically(path.join(linkDir, 'sub', 'escape.ndjson'), [HEADER]));
  assert.strictEqual(fs.existsSync(path.join(realDir, 'escape.ndjson')), false);
  assert.strictEqual(fs.existsSync(path.join(nestedReal, 'escape.ndjson')), false);
  // a parent-directory segment that steps back out of the link is refused, though the normalized path holds no link
  assert.throws(() => manifest.validateOutputPath(`${linkDir}${path.sep}..${path.sep}stepped.ndjson`), /step back out/);
  assert.strictEqual(manifest.validateOutputPath(path.join(tmpRoot, 'plain-out.ndjson')), path.join(tmpRoot, 'plain-out.ndjson'));

  // the source a reporter reads is refused with its reason, never silently dropped; only a missing file is empty
  assert.throws(() => discover.loadFileTests(path.join(linkDir, 'sub', 'secret.test.js')), /symlink or junction/);
  assert.throws(() => discover.loadFileTests(path.join(tmpRoot, 'CONIN$')), /reserved device name/);
  assert.throws(() => discover.loadFileTests(nestedReal), /not a regular file/);
  assert.deepStrictEqual(discover.loadFileTests(path.join(tmpRoot, 'missing.test.js')).tests, []);

  // Discovery refuses direct and ancestor junctions/symlinks, drive-relative paths, and reserved names
  const inRoot = { projectRoot: newProject('refused-inputs') };
  assert.throws(() => discover.discoverFiles([linkDir], inRoot), /symlink or junction/);
  assert.throws(() => discover.discoverFiles([path.join(linkDir, 'sub')], inRoot), /symlink or junction/);
  assert.throws(() => discover.discoverFiles([path.join(linkDir, 'sub', 'secret.test.js')], inRoot), /symlink or junction/);
  assert.throws(() => discover.discoverFiles(['C:rel.test.js'], inRoot), /drive-relative/);
  assert.throws(() => discover.discoverFiles([path.join(tmpRoot, 'NUL .test.js')], inRoot), /reserved device name/);
  const out = `--out=${path.join(tmpRoot, 'ok-out.ndjson')}`;
  assert.throws(() => discover.runCli([out, `--root=${path.join(linkDir, 'sub')}`, realDir]), /symlink or junction/);
  assert.throws(() => discover.runCli([out, `--root=${linkDir}`, realDir]), /symlink or junction/);
  const noFolder = path.join(realDir, 'a-file');
  fs.writeFileSync(noFolder, '');
  assert.throws(() => discover.runCli([out, `--root=${noFolder}`, realDir]), /ancestor is not a directory/);
  writeFile(nestedReal, 'files.txt', `${path.join(nestedReal, 'secret.test.js')}\n`);
  assert.throws(() => discover.runCli([out, `--files-from=${path.join(linkDir, 'sub', 'files.txt')}`]), /symlink or junction/);
  assert.throws(() => manifest.validateOutputPath('dir:stream/../out.ndjson'), /alternate data streams/);
  assert.throws(() => manifest.validateOutputPath(`${tmpRoot}${path.sep}dir:stream${path.sep}..${path.sep}out.ndjson`), /alternate data streams/);
  const invalidUtf8List = path.join(tmpRoot, 'invalid-files.txt');
  fs.writeFileSync(invalidUtf8List, Buffer.from([0x61, 0xff, 0x0a]));
  assert.throws(() => discover.runCli([out, `--files-from=${invalidUtf8List}`]), /invalid --files-from path/);
  const invalidUtf8Source = path.join(tmpRoot, 'bad-utf8.test.js');
  fs.writeFileSync(invalidUtf8Source, Buffer.from([0x61, 0xff]));
  assert.throws(() => discover.discoverFiles([invalidUtf8Source], { projectRoot: tmpRoot, framework: 'jest' }), /bad-utf8\.test\.js/);
}));

test('safe atomic writer preserves primary error when cleanup unlinkSync fails after a failed write', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6819', () => {
  const outPath = path.join(tmpRoot, 'cleanup-mask', 'results.ndjson');
  const origRename = fs.renameSync;
  const origUnlink = fs.unlinkSync;
  const leftoverTemps = [];
  const primaryErr = new Error('primary-rename-failure');
  const cleanupErr = Object.assign(new Error('cleanup-ebusy'), { code: 'EBUSY' });
  fs.renameSync = () => {
    throw primaryErr;
  };
  fs.unlinkSync = (p) => {
    leftoverTemps.push(p);
    throw cleanupErr;
  };
  try {
    assert.throws(
      () => manifest.writeNdjsonAtomically(outPath, [HEADER]),
      (thrown) => thrown === primaryErr && Array.isArray(thrown.suppressed) && thrown.suppressed.includes(cleanupErr)
    );
    assert.strictEqual(leftoverTemps.length, 1);
  } finally {
    fs.renameSync = origRename;
    fs.unlinkSync = origUnlink;
    for (const tempFile of leftoverTemps) {
      if (fs.existsSync(tempFile)) {
        fs.unlinkSync(tempFile);
      }
    }
  }
}));

test('writeNdjsonAtomically preserves primary errors with frozen, non-writable, getter-only, throwing, or falsy values and skips unlink when openSync fails', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6820', () => {
  const outPath = path.join(newProject('cleanup-edges'), 'out', 'edges.ndjson');

  const frozen = Object.freeze(new Error('primary-frozen'));
  const nonWritable = new Error('primary-readonly');
  Object.defineProperty(nonWritable, 'suppressed', { value: undefined, writable: false, configurable: false });
  const getterOnly = new Error('primary-getter');
  Object.defineProperty(getterOnly, 'suppressed', { get: () => undefined, configurable: false });
  const throwingGetter = new Error('primary-throwing-getter');
  Object.defineProperty(throwingGetter, 'suppressed', {
    get: () => { throw new Error('getter-exploded'); },
    configurable: false
  });
  const nullProtoCleanup = Object.assign(Object.create(null), { code: 'EIO' });

  const cases = [
    { primary: frozen, cleanup: new Error('unlink-frozen'), expectText: ['unlink-frozen'] },
    { primary: nonWritable, cleanup: new Error('unlink-readonly'), expectText: ['unlink-readonly'] },
    { primary: getterOnly, cleanup: new Error('unlink-getter'), expectText: ['unlink-getter'] },
    { primary: throwingGetter, cleanup: new Error('unlink-throwing'), expectText: ['getter-exploded', 'unlink-throwing'] },
    { primary: '', cleanup: new Error('unlink-falsy'), expectText: ['unlink-falsy'] },
    { primary: nonWritable, cleanup: nullProtoCleanup, expectText: ['unformattable error'] }
  ];
  for (const tc of cases) {
    const { said } = observed(() => withFs('renameSync', () => () => { throw tc.primary; },
      () => withFs('unlinkSync', (unlink) => (target) => {
        unlink(target);
        throw tc.cleanup;
      }, () => {
        assert.throws(() => manifest.writeNdjsonAtomically(outPath, [HEADER]), (thrown) => thrown === tc.primary);
      })));
    for (const expected of tc.expectText) {
      assert.ok(said.includes(expected), `expected stderr to include ${expected}, got: ${said}`);
    }
  }

  // openSync failing with EEXIST must never unlink a file it did not create
  const eexist = Object.assign(new Error('already exists'), { code: 'EEXIST' });
  let unlinkCalls = 0;
  withFs('openSync', () => () => { throw eexist; }, () => withFs('unlinkSync', () => () => { unlinkCalls++; }, () => {
    assert.throws(() => manifest.writeNdjsonAtomically(outPath, [HEADER]), (thrown) => thrown === eexist);
  }));
  assert.strictEqual(unlinkCalls, 0);
}));

test('a failed close or a broken error stream never replaces the error that came first', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6821', () => {
  const file = writeFile(tmpRoot, 'close-mask.txt', 'abc');
  const closeFailure = new Error('close failed');
  const failingClose = (close) => (fd) => {
    close(fd);
    throw closeFailure;
  };
  withFs('closeSync', failingClose, () => {
    const readFailure = new Error('read failed');
    withFs('readSync', () => () => { throw readFailure; }, () => {
      assert.throws(() => manifest.readPlainFileSync(file, 10),
        (thrown) => thrown === readFailure && thrown.suppressed.includes(closeFailure));
    });
    assert.throws(() => manifest.readPlainFileSync(file, 10), (thrown) => thrown === closeFailure);
  });

  const frozen = Object.freeze(new Error('primary-frozen'));
  const guarded = Object.defineProperty(new Error('primary-guarded'), 'suppressed', { get() { throw new Error('unreadable'); }, set() {} });
  const originalWrite = process.stderr.write;
  process.stderr.write = () => { throw new Error('stderr is gone'); };
  try {
    for (const primary of [frozen, guarded]) {
      withFs('renameSync', () => () => { throw primary; }, () => withFs('unlinkSync', (unlink) => (target) => {
        unlink(target);
        throw new Error('cleanup failed');
      }, () => {
        assert.throws(() => manifest.writeNdjsonAtomically(path.join(tmpRoot, 'broken-stderr', 'o.ndjson'), ['{}']),
          (thrown) => thrown === primary);
      }));
    }
  } finally {
    process.stderr.write = originalWrite;
  }
}));

test('a path is checked as it is given: white space at an edge, a drive-relative path and a step out are refused before anything resolves them', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6822', () => {
  assertRefusals([
    [' out.ndjson', /white space/], ['out.ndjson ', /white space/], ['out.ndjson\n', /white space/], ['\tout.ndjson', /white space/],
    [`${path.join(tmpRoot, 'out.ndjson')}\r\n`, /white space/], ['a\u202Eb.ndjson', /direction of text/],
    ['CLOCK$', /reserved device name/], ['nul .txt', /reserved device name/]
  ], (given) => manifest.validateOutputPath(given));
  const { givenPaths } = VECTORS;
  for (const given of givenPaths.refused) {
    assert.throws(() => manifest.validateOutputPath(given), undefined, given);
  }
  for (const given of givenPaths.accepted) {
    assert.doesNotThrow(() => manifest.validateOutputPath(given), given);
  }
  const isGiven = (codePoint) => {
    try {
      manifest.validateOutputPath(`${String.fromCodePoint(codePoint)}out.ndjson`);
      return true;
    } catch (refused) {
      return false;
    }
  };
  assert.deepStrictEqual([0x1C, 0x1F, 0x85, 0xA0, 0xFEFF, 0x2009, 0xA1, 0x200B].map(isGiven),
    [false, false, false, false, false, false, true, true]);
  const projectRoot = newProject('guarded-root');
  const outside = newProject('guarded-outside');
  writeFile(outside, 'secret.test.js', `test('LEAKED', veridgerCase('${caseNo(1)}', () => {}));\n`);
  writeFile(projectRoot, 'plain.txt', 'x');
  const drive = /^[A-Za-z]:/.test(tmpRoot) ? tmpRoot.slice(0, 2) : 'D:';
  assertRefusals([
    [`${drive}..\\guarded-outside\\secret.test.js`, /drive-relative/], [`${drive}secret.test.js`, /drive-relative/],
    ['\\\\host\\share\\a.test.js', /UNC and device/], ['//host/share/a.test.js', /UNC and device/], ['\\??\\C:\\a.test.js', /UNC and device/],
    ['a.test.js:stream', /alternate data streams/], ['NUL.test.js', /reserved device name/], [' a.test.js', /white space/],
    ['../guarded-outside/secret.test.js', /leaves the project root/], ['..', /leaves the project root/],
    [`plain.txt${path.sep}..${path.sep}a.test.js`, /step back over a file/]
  ], (given) => discover.loadFileTests(given, { projectRoot }));

  // a folder whose name starts with two dots is a folder like any other: it is no step out, and its path is kept
  const dotted = writeFile(projectRoot, '..dir/a.test.js', `test('kept', veridgerCase('${caseNo(1)}', () => {}));\n`);
  assert.deepStrictEqual(discover.loadFileTests('..dir/a.test.js', { projectRoot }).find(['kept']).caseIds, [caseNo(1)]);
  assert.strictEqual(manifest.sanitizePath(dotted, projectRoot), '..dir/a.test.js');
  assert.strictEqual(manifest.sanitizePath(path.join(outside, 'secret.test.js'), projectRoot), 'secret.test.js');
}));

test('a path from the root without a drive is looked at on the drive of its base, before it is resolved', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6823', () => {
  const base = newProject('drive-base');
  linkFolder(newProject('drive-target'), path.join(base, 'link'));
  const { root } = path.parse(base);
  const given = `${path.sep}${base.slice(root.length)}${path.sep}link${path.sep}..${path.sep}plain.txt`;
  const looked = [];
  withFs('lstatSync', (lstat) => (target, ...rest) => {
    looked.push(target);
    return lstat(target, ...rest);
  }, () => assert.throws(() => manifest.validateSafePath(given, 'path', base), /step back out/));
  assert.ok(looked.length > 0);
  assert.deepStrictEqual(looked.filter((target) => path.parse(target).root !== root), []);
}));

test('the project root is a folder that no link leads to, and a file is checked before its path is resolved', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6824', () => {
  const real = newProject('root-real');
  const file = writeFile(real, 'plain.test.js', "veridgerKind('UNIT');\ntest('t', () => {});\n");
  const link = path.join(tmpRoot, 'root-link');
  linkFolder(real, link);
  for (const [projectRoot, expected] of [[link, /symlink or junction/], [file, /not a directory/], [path.join(real, 'missing'), /no folder/]]) {
    assert.throws(() => discover.loadFileTests(file, { projectRoot }), expected);
    assert.throws(() => discover.discoverFiles([file], { projectRoot }), expected);
    assert.throws(() => discover.runCli([`--out=${path.join(real, 'o.ndjson')}`, `--root=${projectRoot}`, file], 'jest'), expected);
  }
  // a run without a test file reads no source, and still writes nothing for such a root, also where the output itself is fine
  const vitestAtLink = (settings) => {
    const reporter = new VeridgerVitestReporter({ ...settings, projectRoot: undefined });
    reporter.onInit({ config: { root: link } });
    return reporter;
  };
  for (const [runner, report] of Object.entries({
    jest: (settings) => new VeridgerJestReporter({ rootDir: link }, { ...settings, projectRoot: link }).onRunComplete(new Set()),
    vitest: (settings) => vitestAtLink(settings).onTestRunEnd([], [], 'passed'),
    node: (settings) => writeRun(nodeReporter.collectNodeTestEvents([], { projectRoot: link }), settings)
  })) {
    const { tests, results, said, exitCode } = reported(real, report);
    assert.deepStrictEqual([tests, results, exitCode], [null, null, 1], runner);
    assert.match(said, /symlink or junction/, runner);
  }
  assert.throws(() => discover.loadFileTests('   ', { projectRoot: real }), /must not be blank/);
  assert.throws(() => manifest.readPlainFileSync(`${link}${path.sep}..${path.sep}plain.txt`, 10), /step back out/);
}));

test('a folder that became a link while the output was written gets no file', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6825', () => {
  const root = newProject('swap-output');
  const outside = newProject('swap-output-outside');
  const parent = path.join(root, 'out');
  const aside = path.join(root, 'aside');
  let temporary = null;
  let thrown = null;
  withFs('closeSync', (close) => (fd) => {
    close(fd);
    if (temporary === null) {
      [temporary] = namesIn(parent);
      fs.renameSync(parent, aside);
      linkFolder(outside, parent);
      // a file of somebody else that has the name of the temporary file
      writeFile(outside, temporary, 'theirs');
    }
  }, () => assert.throws(() => manifest.writeNdjsonAtomically(path.join(parent, 'm.ndjson'), [HEADER]), (refused) => {
    thrown = refused;
    return /symlink or junction/.test(refused.message);
  }));
  assert.deepStrictEqual(namesIn(outside), [temporary]);
  assert.strictEqual(fs.readFileSync(path.join(outside, temporary), 'utf8'), 'theirs');
  // the file that was left behind is told with the error
  assert.deepStrictEqual(namesIn(aside), [temporary]);
  assert.strictEqual(thrown.suppressed.length, 1);
  assert.ok(thrown.suppressed[0].message.includes(path.join(parent, temporary)), thrown.suppressed[0].message);
  assert.match(thrown.suppressed[0].message, /was not removed/);
}));

test('the migration script takes the paths that discovery takes, writes its answer whole, and tells a wrong argument in one line', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6826', () => {
  const root = newProject('migrate');
  const outside = newProject('migrate-outside');
  const kept = writeFile(outside, 'kept.json', 'kept');
  const link = path.join(root, 'link');
  linkFolder(outside, link);
  const file = writeFile(root, 'a.test.js', "const sdk = require('./veridger-sdk.js');\ntest('a', () => {});\n");
  const listOf = (name, ...files) => writeFile(root, name, files.map((entry) => `${entry}\0`).join(''));
  const list = listOf('files.txt', file);
  const out = path.join(root, 'answer.json');
  const run = (...args) => {
    const { status, stderr } = childProcess.spawnSync(process.execPath, [path.join(__dirname, 'veridger-js-migrate.js'), ...args],
      { cwd: root, encoding: 'utf8' });
    return [status, stderr];
  };
  const given = { root: `--root=${root}`, files: `--files0-from=${list}`, out: `--out=${out}` };
  const runWith = (changed) => run(...Object.values({ ...given, ...changed }));
  assert.deepStrictEqual(run(...Object.values(given)), [0, '']);
  assert.deepStrictEqual(JSON.parse(fs.readFileSync(out, 'utf8')).map((source) => [source.path, source.tests.length]), [['a.test.js', 1]]);

  const steppedOut = `${link}${path.sep}..${path.sep}a.test.js`;
  for (const [changed, expected] of [
    [{ out: `--out=${path.join(link, 'kept.json')}` }, /symlink or junction/], [{ out: `--out=${path.join(link, 'new.json')}` }, /symlink or junction/],
    [{ out: `--out=${out} ` }, /white space/], [{ out: '--out=' }, /must not be blank/], [{ root: `--root=${link}` }, /symlink or junction/],
    [{ root: `--root=${file}` }, /not a directory/], [{ files: `--files0-from=${listOf('stepped.txt', steppedOut)}` }, /step back out/],
    [{ files: `--files0-from=${listOf('linked.txt', path.join(link, 'a.test.js'))}` }, /symlink or junction/],
    [{ files: `--files0-from=${listOf('left.txt', path.join('..', path.basename(outside), 'kept.json'))}` }, /leaves the project root/],
    [{ more: `--sdk=${outside}` }, /--sdk path is not a file/], [{ more: `--sdk=${path.join(root, 'absent.js')}` }, /--sdk path does not exist/],
    [{ more: `--sdk=${path.join(link, 'veridger-sdk.js')}` }, /symlink or junction/], [{ more: 'badarg' }, /unknown argument: "badarg"/],
    [{ more: given.root }, /given twice/], [{ root: '--sdk=sdk.js' }, /--root=<path> is required/]
  ]) {
    const [status, stderr] = runWith(changed);
    assert.strictEqual(status, 2, stderr);
    assert.match(stderr, /^veridger-js-migrate: [^\n]+\n$/);
    assert.match(stderr, expected);
  }
  assert.strictEqual(fs.readFileSync(kept, 'utf8'), 'kept');
  assert.deepStrictEqual(namesIn(outside), ['kept.json']);
}));

test('the migration script reads each module of a declaration by itself and quotes a path', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8122', () => {
  const root = newProject('migrate-declarations');
  const sources = {
    'object.test.js': "const opts = { a: 1 }, sdk = require('./veridger-sdk.js');\ntest('t', () => {});\n",
    'second.test.js': "const { a } = require('./a.js'), { veridgerCase } = require('./veridger-sdk.js');\n"
      + "test('t', veridgerCase({ testRef: 'first', testRef: 'second', kind: 'UNIT', kind: 'INT' }, () => {}));\n",
    'quote.test.js': "const a = require('./a.js');\ntest('t', () => {});\n",
    'computed.test.js': "const { veridgerCase } = require('./veridger-sdk.js');\ntest('t', veridgerCase({ testRef: ref }, () => {}));\n"
  };
  Object.entries(sources).forEach(([name, source]) => writeFile(root, name, source));
  const list = writeFile(root, 'files.txt', Object.keys(sources).map((name) => `${path.join(root, name)}\0`).join(''));
  const sdk = writeFile(root, "it's/veridger-sdk.js", '');
  const out = path.join(root, 'answer.json');
  const { status, stderr } = childProcess.spawnSync(process.execPath, [path.join(__dirname, 'veridger-js-migrate.js'), `--root=${root}`,
    `--files0-from=${list}`, `--out=${out}`, `--sdk=${sdk}`], { encoding: 'utf8' });
  assert.deepStrictEqual([status, stderr], [0, '']);
  const answers = new Map(JSON.parse(fs.readFileSync(out, 'utf8')).map((answer) => [answer.path, answer]));
  const importsOf = (name) => {
    const { at, before, caseName, kindName, separator, after } = answers.get(name).imports;
    const names = [caseName, kindName].filter(Boolean).join(separator);
    return `${sources[name].slice(0, at)}${before}${names}${after}${sources[name].slice(at)}`.split("\ntest('t'")[0];
  };
  assert.strictEqual(importsOf('object.test.js'), "const opts = { a: 1 }, sdk = require('./veridger-sdk.js');\n"
    + "const { veridgerCase, veridgerKind } = require('./veridger-sdk.js');");
  assert.strictEqual(importsOf('second.test.js'),
    "const { a } = require('./a.js'), { veridgerCase, veridgerKind } = require('./veridger-sdk.js');");
  assert.strictEqual(importsOf('quote.test.js'), "const a = require('./a.js');\n"
    + "const { veridgerCase, veridgerKind } = require('./it\\'s/veridger-sdk.js');");
  // of a name that is written twice, the last value is the one that a run saw
  const [{ refs, kind, refusal }] = answers.get('second.test.js').tests;
  assert.deepStrictEqual([refs, kind, refusal], [['second'], 'INT', null]);
  assert.match(answers.get('computed.test.js').tests[0].refusal, /testRef of its veridgerCase is not a text written there/);
}));

test('every script that reads sources says in one line why it refuses, and ends with the code 2', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8123', () => {
  for (const name of ['js-discover', 'jest-discover', 'vitest-discover', 'js-migrate']) {
    const { status, stderr } = childProcess.spawnSync(process.execPath, [path.join(__dirname, `veridger-${name}.js`), '--none'],
      { encoding: 'utf8' });
    assert.strictEqual(status, 2, name);
    assert.match(stderr, new RegExp(`^veridger-${name}: [^\\n]*--none[^\\n]*\\n$`));
  }
}));

test('a folder swapped for a link after the paths were checked never gives a file from outside', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6827', () => {
  const outside = newProject('swap-outside');
  writeFile(outside, 't.test.js', "test('LEAKED_SECRET', () => {});\n");
  const swapped = (name) => {
    const projectRoot = newProject(name);
    for (const folder of ['a', 'sub']) {
      writeFile(projectRoot, `${folder}/t.test.js`, `test('${folder} case', () => {});\n`);
    }
    const swap = () => {
      fs.renameSync(path.join(projectRoot, 'sub'), path.join(projectRoot, 'aside'));
      linkFolder(outside, path.join(projectRoot, 'sub'));
    };
    return { projectRoot, inputs: [path.join(projectRoot, 'a'), path.join(projectRoot, 'sub')], swap };
  };
  // `folder` is the one whose file is about to be opened when the other folder is swapped
  for (const [name, folder] of [['swap-between-files', 'a'], ['swap-at-open', 'sub']]) {
    const { projectRoot, inputs, swap } = swapped(name);
    let done = false;
    withFs('openSync', (open) => (file, ...rest) => {
      if (!done && file === path.join(projectRoot, folder, 't.test.js')) {
        done = true;
        swap();
      }
      return open(file, ...rest);
    }, () => {
      assert.throws(() => discover.discoverFiles(inputs, { projectRoot, framework: 'jest' }), /symlink or junction|changed while it was read/, name);
    });
    assert.strictEqual(done, true, `${name}: the folder was swapped`);
  }
}));

test('the Jest reporter writes the tests and the results by number, with retries, disabled tests and masked messages', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6828', () => {
  const root = newProject('jest-proj');
  const titles = ['adds item', 'retries network mock', 'disabled case', 'todo case', 'fails assertion', 'crashes with type error'];
  const file = writeFile(root, 'src/cart.test.ts', [
    "veridgerKind('UNIT');",
    "describe('Cart', () => {",
    ...titles.map((title, index) => `  test${{ 'disabled case': '.skip', 'todo case': '.todo' }[title] || ''}('${title}', veridgerCase('${caseNo(index + 1)}', () => {}));`),
    "  test('fix ACME-I-0001 later', () => {});",
    '});'
  ]);
  const broken = writeFile(root, 'src/broken.test.ts',
    `veridgerKind('UNIT');\ntest('never runs', veridgerCase('${caseNo(9)}', () => {}));\ntest.skip('off', veridgerCase('${caseNo(10)}', () => {}));\n`);
  const { header, tests, results, said, exitCode, reporter } = runJest(root, [
    [file, [
      jestResult(['Cart', 'adds item'], 'passed', { duration: 12.4, invocations: 1, tags: ['unit', 'fast'] }),
      jestResult(['Cart', 'retries network mock'], 'passed', {
        duration: 34, invocations: 3, retryReasons: ['\u001B[31mError: timed out ACME-I-0011\u001B[0m\n  at stack:1']
      }),
      jestResult(['Cart', 'disabled case'], 'pending', { duration: 0 }),
      jestResult(['Cart', 'todo case'], 'todo', { duration: 0 }),
      jestResult(['Cart', 'fails assertion'], 'failed', {
        duration: 8, invocations: 2,
        failureMessages: ['Error: expect(received).toBe(expected) ACME-I-0099\nExpected: 2\nReceived: 1'],
        failureDetails: [{ matcherResult: { pass: false } }]
      }),
      jestResult(['Cart', 'crashes with type error'], 'failed', {
        duration: 4, failureMessages: ['TypeError: cannot read properties of undefined\n  at cart.ts:10'],
        failureDetails: [{ name: 'TypeError' }]
      }),
      jestResult(['Cart', 'fix ACME-I-0001 later'], 'failed', { failureMessages: ['no'] })
    ]],
    [broken, [], { testExecError: { message: 'SyntaxError: Unexpected token' } }]
  ]);
  assert.deepStrictEqual(header, {
    format_version: 3, kind: 'header', tool: 'veridger-jest-reporter', tool_version: BUILD_VERSION, suite: 'jest'
  });
  assert.deepStrictEqual(tests.get('src/cart.test.ts > Cart > adds item'), {
    format_version: 3, kind: 'test', name: 'src/cart.test.ts > Cart > adds item', case_kind: 'UNIT', case_ids: [caseNo(1)],
    framework: 'jest', path: 'src/cart.test.ts'
  });
  assert.deepStrictEqual(Array.from(tests.values()).filter((row) => row.disabled).map((row) => row.name),
    ['src/cart.test.ts > Cart > disabled case', 'src/cart.test.ts > Cart > todo case', 'src/broken.test.ts > off']);
  assert.deepStrictEqual(tests.get('src/cart.test.ts > Cart > fix ACME-I-0001 later').case_ids, [], 'a number of the ledger in a title stays');

  const result = (number, more) => ({ format_version: 3, kind: 'result', case_id: caseNo(number), ...more });
  assert.deepStrictEqual(Array.from(results.values()), [
    result(1, { outcome: 'PASS', duration_ms: 12 }),
    result(2, { outcome: 'PASS', flaky: true, attempts: 3, duration_ms: 34, message: 'Error: timed out [id]' }),
    // the two that the source turns off are in the manifest alone
    result(5, { outcome: 'FAIL', attempts: 2, duration_ms: 8, message: 'Error: expect(received).toBe(expected) [id]' }),
    result(6, { outcome: 'ERROR', duration_ms: 4, message: 'TypeError: cannot read properties of undefined' }),
    // the file could not run: the test in it is an ERROR and never missing; the one that is off is no failure
    result(9, { outcome: 'ERROR', message: 'SyntaxError: Unexpected token' })
  ]);
  // the test without a number has no result, and that is said; the outcome of the run stays the one of Jest
  assert.match(said, /1 of 9 tests have no test case number/);
  assert.strictEqual(exitCode, undefined);
  assert.strictEqual(reporter.getLastError(), undefined);
}));

test('the Vitest reporter records the tests, the retries and the skips of a run at its onTestRunEnd', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6829', () => {
  const root = newProject('vitest-proj');
  const file = writeFile(root, 'src/order.spec.ts', [
    "veridgerKind('E2E');",
    "describe('Order', () => {",
    ...['creates order', 'retries payment', 'skipped in source', 'skipped at runtime']
      .map((title, index) => `  test${title === 'skipped in source' ? '.skip' : ''}('${title}', veridgerCase('SHOP-TC-E2E-000${index + 1}', () => {}));`),
    '});'
  ]);
  const second = runVitest(root, [vitestModule({ moduleId: file, children: [{ suite: 'Order', children: [
    { test: 'creates order', state: 'passed', duration: 9, meta: { tags: ['checkout'], title: 'of the project' } },
    { test: 'retries payment', state: 'passed', duration: 45, retryCount: 1, errors: [{ message: 'gateway busy ACME-I-0002' }] },
    { test: 'skipped in source', state: 'skipped', mode: 'skip' },
    { test: 'skipped at runtime', state: 'skipped' }
  ] }] })]);
  assert.strictEqual(second.header.suite, 'vitest');
  assert.deepStrictEqual(second.tests.get('src/order.spec.ts > Order > creates order'), {
    format_version: 3, kind: 'test', name: 'src/order.spec.ts > Order > creates order', case_kind: 'E2E',
    case_ids: ['SHOP-TC-E2E-0001'], framework: 'vitest', path: 'src/order.spec.ts'
  });
  assert.strictEqual(second.tests.get('src/order.spec.ts > Order > skipped in source').disabled, true);
  assert.strictEqual(second.tests.get('src/order.spec.ts > Order > skipped at runtime').disabled, undefined);
  const { outcome, flaky, attempts, message } = second.results.get('SHOP-TC-E2E-0002');
  assert.deepStrictEqual([outcome, flaky, attempts, message], ['PASS', true, 2, 'gateway busy [id]']);
  assert.strictEqual(second.results.has('SHOP-TC-E2E-0003'), false, 'off in the source: in the manifest alone');
  assert.strictEqual(second.results.get('SHOP-TC-E2E-0004').outcome, 'SKIP');

  const third = runVitest(root, [vitestModule({ relativeModuleId: 'src/order.spec.ts', children: [{ suite: 'Order', children: [
    { test: 'retries payment', state: 'passed', errors: [{ message: 'retry once' }], duration: 22, retryCount: 1, meta: { tags: ['e2e'] } },
    { test: 'creates order', state: 'skipped' }
  ] }] })]);
  assert.strictEqual(third.tests.get('src/order.spec.ts > Order > creates order').disabled, undefined);
  assert.strictEqual(third.results.get('SHOP-TC-E2E-0001').outcome, 'SKIP');
  assert.strictEqual(third.results.get('SHOP-TC-E2E-0002').flaky, true);
  assert.strictEqual(third.results.get('SHOP-TC-E2E-0002').attempts, 2);
}));

test('static discovery collects nested suites and skip/xit/todo and never executes user code', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6830', () => {
  const root = newProject('discover-proj');
  writeFile(root, 'src/cart.test.ts', [
    "veridgerKind('INT');",
    "throw new Error('must never execute during discovery');",
    "// it('commented out', () => {});",
    "/* test('block commented', () => {}); */",
    "describe('Cart', () => {",
    "  /** A comment of the test. */",
    "  it('adds an item', () => { const re = /foo\\/bar/; });",
    "  test.skip('skips directly', () => {});",
    "  xit('classic xit', () => {});",
    "  test.todo('planned todo');",
    "  describe.skip('Disabled group', () => {",
    "    it('inherits disabled', () => {});",
    "  });",
    "  xdescribe('Classic disabled group', () => {",
    "    test('also disabled', () => {});",
    "  });",
    "  it.each([1, 2])('handles %i', () => {});",
    "});"
  ]);
  const out = path.join(root, 'manifest.ndjson');
  assert.strictEqual(discover.runCli([`--out=${out}`, `--root=${root}`, path.join(root, 'src')], 'jest'), 7);
  const [header, ...rows] = readNdjson(out);
  assert.deepStrictEqual(header, {
    format_version: 3, kind: 'header', tool: 'veridger-jest-discover', tool_version: BUILD_VERSION, suite: 'jest'
  });
  assert.deepStrictEqual(rows[0], {
    format_version: 3, kind: 'test', name: 'src/cart.test.ts > Cart > adds an item', case_kind: 'INT', case_ids: [],
    framework: 'jest', path: 'src/cart.test.ts'
  });
  assert.deepStrictEqual(rows.map((row) => [row.name.slice('src/cart.test.ts > Cart > '.length), row.disabled === true]), [
    ['adds an item', false], ['skips directly', true], ['classic xit', true], ['planned todo', true],
    ['Disabled group > inherits disabled', true], ['Classic disabled group > also disabled', true], ['handles %i', false]
  ]);
}));

test('the suite is the framework unless one is set, and files of several frameworks need one', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6831', () => {
  const root = newProject('suites');
  const jest = writeFile(root, 'a.test.js', "veridgerKind('UNIT');\ntest('a', () => {});\n");
  const node = writeFile(root, 'b.test.js', "const test = require('node:test');\nveridgerKind('UNIT');\ntest('b', () => {});\n");
  const out = path.join(root, 'm.ndjson');
  const suiteOf = (...args) => {
    discover.runCli([`--out=${out}`, `--root=${root}`, ...args], null);
    return readNdjson(out)[0].suite;
  };
  assert.strictEqual(suiteOf(jest), 'jest');
  assert.strictEqual(suiteOf(node), 'node-test');
  assert.strictEqual(suiteOf('--framework=mocha', jest, node), 'mocha');
  assert.strictEqual(suiteOf('--suite=web', jest, node), 'web');
  assert.strictEqual(suiteOf('--suite= ', jest), 'jest');
  assert.throws(() => suiteOf(jest, node), /several frameworks \(jest, node-test\).*--suite/);
  assert.throws(() => suiteOf('--suite=a b', jest), /invalid suite name/);

  const names = (options) => {
    const { suite, variant } = runJest(root, [[jest, [jestResult(['a'], 'passed')]]], options).header;
    return [suite, variant];
  };
  assert.deepStrictEqual(names({}), ['jest', undefined]);
  assert.deepStrictEqual(names({ suite: 'web', variant: 'ubuntu' }), ['web', 'ubuntu']);
  assert.deepStrictEqual(names({ framework: 'jest-dom' }), ['jest-dom', undefined]);
  process.env.VERIDGER_SUITE = 'from-env';
  process.env.VERIDGER_VARIANT = 'node-24';
  try {
    assert.deepStrictEqual(names({}), ['from-env', 'node-24']);
    assert.deepStrictEqual(names({ suite: 'web' }), ['web', 'node-24']);
  } finally {
    delete process.env.VERIDGER_SUITE;
    delete process.env.VERIDGER_VARIANT;
  }
  assert.throws(() => names({ suite: 'a/b' }), /invalid suite name/);
  assert.throws(() => names({ variant: 'a/b' }), /invalid variant name/);
}));

test('every way to write the numbers is read or refused, never passed over', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6832', () => {
  const idsOf = (call) => testsOfSource('number-forms', `test('t', ${call});\n`)[0].caseIds;
  const one = caseNo(1);
  for (const call of [
    `veridgerCase('${one}', () => {})`, `(veridgerCase("${one}", () => {}))`, `((sdk.veridgerCase((\`${one}\`), (() => {}))))`,
    `a.b.veridgerCase(['${one}'], () => {})`, `veridgerCase([('${one}'),], () => {},)`, `veridgerCase<Fn>('${one}', () => {}) as Fn`,
    `veridgerCase('${one}', () => {}) as unknown as Fn<Row>[]`, `(veridgerCase('${one}', () => {}) satisfies Fn)`,
    `{ timeout: 5 }, veridgerCase('${one}', callback)`, `veridgerCase('${one}', async function named() {}), 5000`
  ]) {
    assert.deepStrictEqual(idsOf(call), [one], call);
  }
  assert.deepStrictEqual(idsOf(`veridgerCase(['${one}', '${caseNo(2)}'], () => {})`), [one, caseNo(2)]);
  const asText = /must be written in the call as texts/;
  assertRefusals([
    ["veridgerCase({ testRef: 'x' }, () => {})", /and no object.*the ledger keeps/], ['veridgerCase({ ...base }, () => {})', /and no object/],
    ['veridgerCase(NUMBER, () => {})', asText], ['veridgerCase(numbers(), () => {})', asText], ['veridgerCase([...NUMBERS], () => {})', asText],
    [`veridgerCase(['${one}', , '${caseNo(2)}'], () => {})`, asText], ['veridgerCase(`SHOP-TC-UNIT-${n}`, () => {})', asText],
    [`veridgerCase('${one}' + '', () => {})`, asText], [`veridgerCase(on ? '${one}' : '${one}', () => {})`, asText],
    ['veridgerCase([1], () => {})', asText], ['veridgerCase(null, () => {})', asText], ["veridgerCase('', () => {})", /is no test case number/],
    ['veridgerCase(() => {})', /takes two arguments/], [`veridgerCase('${one}')`, /takes two arguments/],
    [`veridgerCase('${one}', '${caseNo(2)}', () => {})`, /takes two arguments/],
    [`wrap(veridgerCase('${one}', () => {}))`, /whole callback argument/], [`on ? veridgerCase('${one}', f) : f`, /whole callback argument/],
    [`veridgerCase('${one}', veridgerCase('${caseNo(2)}', () => {}))`, /whole callback argument/]
  ], idsOf);

  // calls that belong to no test with a title that can be read, and other names for the function
  const alone = /veridgerCase must be the whole callback argument of a test/;
  const renamed = /src\/probe\.test\.ts:\d+: veridgerCase must keep its name and be called by it/;
  assertRefusals([
    [`test(title, veridgerCase('${one}', () => {}));`, alone], [`test(\`t \${n}\`, veridgerCase('${one}', () => {}));`, alone],
    [`const cb = veridgerCase('${one}', () => {});\ntest('t', cb);`, alone], [`beforeAll(veridgerCase('${one}', () => {}));`, alone],
    [`test('t', async (t) => { await t.test(title, veridgerCase('${one}', () => {})); });`, alone],
    ["import { veridgerCase as numbered } from './sdk';\ntest('t', () => {});", renamed],
    ["const { veridgerCase: numbered } = require('./sdk');\ntest('t', () => {});", renamed],
    ["const numbered = sdk.veridgerCase;\ntest('t', () => {});", renamed],
    [`test('t', (0, veridgerCase)('${one}', () => {}));`, renamed], [`test('t', (0, sdk.veridgerCase)('${one}', () => {}));`, renamed],
    [`test('t', veridgerCase?.('${one}', () => {}));`, renamed], [`test('t', sdk['veridgerCase']('${one}', () => {}));`, renamed],
    ...[
      '((0, veridgerCase))', "(0, sdk['veridgerCase'])", "sdk['veridgerCase']<Fn>", '(0, veridgerCase)<Fn>', 'veridgerCase.call', 'veridgerCase.bind(null)',
      '((true && veridgerCase))', '[veridgerCase][0]', "sdk[('veridgerCase')]", "sdk?.['veridgerCase']", '((0, veridger\\u0043ase))'
    ].map((callee) => [`test('t', ${callee}('${one}', () => {}));`, renamed]),
    [`test('t', Reflect.apply(veridgerCase, null, ['${one}', () => {}]));`, renamed],
    ...[
      'const numbered = (veridgerCase);', 'const [numbered] = [veridgerCase];', "const numbered = sdk['veridgerCase'];", 'const all = { veridgerCase };',
      'const numbered = on ? veridgerCase : other;', "const { 'veridgerCase': numbered } = sdk;", "const { ['veridgerCase']: numbered } = sdk;",
      'const { sdk: { veridgerCase: numbered } } = all;', 'const { veridgerCase = other } = sdk;', 'export { veridgerCase };',
      "export { veridgerCase } from './sdk';", 'beforeAll(() => { use(veridgerCase); });'
    ].map((line) => [`${line}\ntest('t', () => {});`, renamed]),
    ...["veridgerCase('N', f) ? a : b", "veridgerCase('N', f) || other", "veridgerCase('N', f)()", "veridgerCase('N', f) as Fn || other",
      ...['!= f', '> f', '< f', '()', '.prop', '!()', '[0]', '| f', 'as'].map((more) => `veridgerCase('N', f) as any ${more}`)]
      .map((argument) => [`test('t', ${argument.replace('N', one)});`, alone]),
    [`test('t', async (t) => { await t.test('s', (0, veridgerCase)('${one}', () => {})); });`, renamed],
    [`test('t', { fn: veridgerCase('${one}', f) }, () => {});`, alone]
  ], (source) => testsOfSource('number-places', source));
  for (const source of [
    "import { veridgerCase } from './sdk';", "const { veridgerCase, veridgerKind } = require('./sdk');",
    'function veridgerCase(ids, fn) { return fn; }', "jest.mock('./sdk', () => ({ veridgerCase: jest.fn() }));", "log('veridgerCase');",
    "const veridgerCase = require('./sdk').veridgerCase;", 'const veridgerCase = sdk.veridgerCase', "import sdk, { type A, veridgerCase } from './sdk'",
    "const names = ['veridgerCase', 'other'];", "test('body', () => { foo['veridgerCase'](); (0, veridgerCase)('N', run); const f = veridgerCase; });"
  ]) {
    assert.strictEqual(titlesOfSource('number-mentions', `${source}\ntest('t', () => {});\n`).pop(), 't', source);
  }
  // a computed key hides the name of a function of the SDK; the same call of any other module is ordinary code
  const hidden = /src\/probe\.test\.ts:\d+: a function of the SDK must be called by its name and not by a computed key/;
  assertRefusals([
    ...["import * as sdk from './veridger-sdk.js';", "import sdk from '../lib/veridger-sdk';", "import sdk, { SDK_VERSION } from './veridger-sdk';",
      "const sdk = require('./veridger-sdk.js');", "const sdk = await import('./veridger-sdk.js');", "import * as sdk from './sdk';\nsdk.veridgerKind;"]
      .map((line) => [`${line}\ntest('t', sdk['veridger' + 'Case']('${one}', () => {}));`, line.includes('sdk.veridgerKind') ? /./ : hidden]),
    ...['sdk[k]', 'sdk[`veridger${s}`]', 'sdk?.[k]', 'sdk[k]<Fn>'].map((callee) => [
      `const sdk = require('./veridger-sdk.js');\ntest('t', ${callee}('${one}', () => {}));`, hidden])
  ], (source) => testsOfSource('computed-calls', source));
  // a module of the project that gives the functions holds more than the SDK, so it may be given away, but its keys must be read
  const withTools = (line) => discover.discoverFiles([writeFile(newProject('computed-kind'), 'a.test.js',
    `const sdk = require('./tools');\nsdk.veridgerKind('UNIT');\n${line}\ntest('last', () => {});`)],
  { projectRoot: path.join(tmpRoot, 'computed-kind') });
  assertRefusals([`test('t', sdk[k]('${one}', () => {}));`, 'const fn = sdk[k];', 'const { [k]: fn } = sdk;']
    .map((line) => [line, /a\.test\.js:3: a function of the SDK must be called by its name/]), withTools);
  assert.strictEqual(withTools('setUp(sdk);').length, 1);
  // whatever else happens to the SDK is told as well: a key that is read and not called, and the SDK given away as a whole
  const asWhole = /src\/probe\.test\.ts:\d+: the SDK must be used by the names of its functions/;
  const loaded = "const s = require('./veridger-sdk.js');\n";
  const given = `('${one}', () => {})`;
  assertRefusals([
    [`test('t', require('./veridger-sdk.js')['veridger' + 'Case']${given});`, hidden],
    [`${loaded}const fn = s['veridger' + 'Case'];`, hidden],
    ["const s: any = require('./veridger-sdk.js');\nconst fn = s[k];", hidden],
    ["const s = (require('./veridger-sdk.js'));\ns[k];", hidden],
    ["const a = 1, s: Tools = await import('./veridger-sdk.js');\ns[k];", hidden],
    ["const s = require('./veridger-sdk.js') as any;\ns[k];", hidden],
    ["import s = require('./veridger-sdk.js');\ns[k];", hidden], ["import { default as s } from './veridger-sdk.js';\ns[k];", hidden],
    ["const s = require(path.join(__dirname, 'veridger-sdk.js'));\ns[k];", hidden],
    ["const s = jest.requireActual('./veridger-sdk.js');\ns[k];", hidden],
    ["(await import('./veridger-sdk.js'))[k];", hidden], ["(require('./veridger-sdk.js') as any)[k];", hidden],
    [`${loaded}test('t', (0, s[k])${given});`, hidden], [`${loaded}test('t', s[k].call(null, '${one}', () => {}));`, hidden],
    [`${loaded}const { [k]: fn } = s;`, hidden], ["import * as s from './veridger-sdk.js';\nconst { [k]: fn } = s;", hidden],
    ["const { [k]: fn } = require('./veridger-sdk.js');", hidden], [`${loaded}(s as any)[k];`, hidden], [`${loaded}s\n[k];`, hidden],
    [`${loaded}const m = s;`, asWhole], [`${loaded}Reflect.get(s, k);`, asWhole], [`${loaded}const all = { s };`, asWhole],
    [`${loaded}const [m] = [s];`, asWhole], [`${loaded}const { ...all } = s;`, asWhole], [`${loaded}(<any>s)[k];`, asWhole],
    [`${loaded}const m = on ? s : other;`, asWhole],
    [`${loaded}export { s };`, asWhole], ["let s;\ns = require('./veridger-sdk.js');", asWhole],
    ["wrap(require('./veridger-sdk.js'));", asWhole],
    ["const { default: s } = await import('./veridger-sdk.js');", asWhole], ["import('./veridger-sdk.js').then((s) => s[k]);", asWhole],
    ["const s = import('./veridger-sdk.js');", asWhole], [`${loaded}s.default[k];`, hidden], [`${loaded}const m = s['default'];`, asWhole],
    ["const load = () => require('./veridger-sdk.js');", asWhole], ["const all = { s: require('./veridger-sdk.js') };", asWhole]
  ], (source) => testsOfSource('hidden-uses', `${source}\ntest('last', () => {});`));
  // a number that a call takes in the arguments of a test is told whatever gives the call, and other texts with a number are not
  const lost = new RegExp(`src/probe\\.test\\.ts:\\d+: the number ${one} is in a call that is not veridgerCase by its name`);
  assertRefusals([`helpers[k]${given}`, `numbered${given}`, `require(file)[k](['${one}'], () => {})`, `{ timeout: 5 }, numbered${given}`]
    .map((argument) => [`test('t', ${argument});`, lost]), (source) => testsOfSource('lost-numbers', source));
  for (const source of [
    `test('${one}', () => {});`, `test.each([rowOf('${one}')])('row %s', () => {});`, `const texts = [textOf('${one}')];`,
    `test('t', () => { check('${one}'); });`, `test('t', { tags: ['${one}'] }, () => {});`,
    "import sdk from './veridger-sdk.js';\nconst { veridgerCase } = sdk;",
    "const assert = require('assert'), s = require('./veridger-sdk.js');\ns.SDK_VERSION;",
    "const s = require('./veridger-sdk.js')\ns?.SDK_VERSION",
    "const { veridgerCase } = require('./veridger-sdk.js') as typeof import('./veridger-sdk.js');",
    "import type * as s from './veridger-sdk.js';\ntype A = 1;",
    "import type { A } from './veridger-sdk.js';\ntype B = A;", "const { SDK_VERSION: v } = require('./veridger-sdk.js');",
    "import './veridger-sdk.js';",
    "const s = require('./veridger-sdk.js');\ntest('body', () => { use(s); });",
    "const s = require('./veridger-sdk.js');\nconst a = { s: 1 }, b = c.s;",
    "jest.mock('./veridger-sdk.js', () => ({}));", "const s = require('./veridger-sdk.js');\nconst v = s.default.SDK_VERSION;"
  ]) {
    assert.strictEqual(titlesOfSource('simple-uses', `${source}\ntest('last', () => {});\n`).pop(), 'last', source);
  }
  for (const source of [
    "import * as handlers from './handlers';\nhandlers[k]();", "const handlers = require('./handlers');\nhandlers['a' + 'b']();",
    "import { SDK_VERSION } from './veridger-sdk';\nhandlers[k]();", "const sdk = require('./veridger-sdk');\nother.sdk[k]();",
    "const sdk = require('./veridger-sdk');\nsdk['SDK_VERSION'].at(0);", "const sdk = require('./veridger-sdk');\ntest('body', () => { sdk[k](); });"
  ]) {
    assert.strictEqual(titlesOfSource('computed-calls', `${source}\ntest('t', () => {});\n`).pop(), 't', source);
  }
  // what a test does in its body says nothing of the test
  assert.deepStrictEqual(idsOf(`() => { veridgerCase('${one}', () => {}); }`), []);
}));

test('a number is read where its runner takes the callback, and refused wherever else a call takes it', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8118', () => {
  const [one, two] = [caseNo(1), caseNo(2)];
  const refuses = (refusals, fileName) => assertRefusals(refusals, (source) => testsOfSource('number-callbacks', source, 'jest', fileName));
  const alone = /src\/probe\.test\.tsx?:\d+: a call of veridgerCase must be the whole callback argument/;
  const lost = /src\/probe\.test\.tsx?:\d+: the number SHOP-TC-UNIT-\d* is in a call that is not veridgerCase by its name/;
  const hidden = /src\/probe\.test\.tsx?:\d+: a function of the SDK must be called by its name and not by a computed key/;
  const numbered = (number, callback = '() => {}') => `veridgerCase('${number}', ${callback})`;
  // a runner calls one callback, so a number on any other argument is none of the test
  refuses([
    [`test('t', ${numbered(one)}, ${numbered(two)});`, alone], [`test('t', () => {}, ${numbered(one)});`, alone],
    [`test('t', { timeout: 5 }, () => {}, ${numbered(one)});`, alone], [`test('t', ...options, ${numbered(one)});`, alone],
    [`function run() {}\ntest('t', run, ${numbered(one)});`, alone], [`const run = async () => {};\ntest('t', run, ${numbered(one)});`, alone],
    [`describe('S', ${numbered(one)}, ${numbered(two)});`, alone]
  ]);
  // whichever function takes the number, and however it and the test are written
  const given = `('${one}', () => {})`;
  refuses([
    `test('t', ${numbered(one, `other('${two}', () => {})`)});`,
    ...['other<any>', 'other<string, number>', 'other<{ a: number }>', 'other<() => void>', 'a.b<string>', 'f?.<string>', 'f?.', 'a[k]', '(0, other)']
      .map((callee) => `test('t', ${callee}${given});`),
    ...['test.each`a`', 'test.each<Row>([1])', 'test.each<{ a: number }>([1])', 'test.skipIf<any>(true)', 'test.skip', "test['skip']", '(0, test)', 'test?.',
      '(on ? test : test.skip)', 'test.unheard.of'].map((callee) => `${callee}('t', other('${one}', callback));`),
    `test('t', '${one}', () => {});`, `test('t', { fn: other('${one}') }, () => {});`, `const callback = other${given};\ntest('t', callback);`,
    `describe('S', other('${one}', () => { it('a', () => {}); }));`, "test('t', other('SHOP-TC-UNIT-' + n, callback));",
    'test(\'t\', other(`SHOP-TC-UNIT-${n}`, callback));', `test(title, async (t) => { await t.test('s', other${given}); });`
  ].map((source) => [source, lost]));
  // the expressions in a template and in JSX are code as any other
  const loaded = "const sdk = require('./veridger-sdk.js');\n";
  refuses([
    [`const s = \`\${require('./veridger-sdk.js')[k]${given}}\`;`, hidden], [`test('t', \`\${${numbered(one)}}\`);`, alone],
    [`const s = \`a \${\`b \${other${given}}\`}\`;`, lost]
  ]);
  const computed = `{sdk[k]${given}}`;
  refuses([
    ...[`<div>${computed}</div>`, `<p title=${computed} />`].map((element) => [`${loaded}const e = ${element};`, hidden]),
    [`const e = <ul><li>{${numbered(one)}}</li></ul>;`, alone]
  ], 'probe.test.tsx');

  // a number that is given to nobody says nothing of a test
  for (const source of [
    `describe('${one}', () => {});`, `test('t', () => check('${one}'));`, `test('t', wrap(() => { check('${one}'); }));`,
    `test('t', () => { on('${one}', () => {}); });`, `test(title, () => { on('${one}', () => {}); });`, `test(title, () => { use(veridgerCase); });`,
    `const known = new Map([['${one}', () => {}]]);`, `it.each<{ id: string }>([{ id: '${one}' }])('row %s', () => {});`,
    `test('t', { tags: ['${one}'] } as Options, () => {});`, `log('${one}');`, `const id: Map<string, () => void> = named('${one}');`
  ]) {
    assert.strictEqual(titlesOfSource('numbers-as-data', `${source}\ntest('last', () => {});\n`).pop(), 'last', source);
  }
}));

test('what is read of the tests of a file is what node:test runs of it', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8119', () => {
  const root = newProject('same-as-node');
  const one = caseNo(1);
  // the SDK of these files notes which test ran the callback of which number
  writeFile(root, 'veridger-sdk.js', ["const fs = require('node:fs');", 'exports.veridgerKind = () => {};',
    'exports.veridgerCase = (ids, callback) => function numbered(t) {',
    '  fs.appendFileSync(`${require.main.filename}.ran`, `${JSON.stringify([t.name, [].concat(ids)])}\\n`);',
    '  return callback.call(this, t);', '};']);
  const head = ["const { describe, it, test } = require('node:test');", "const { veridgerCase, veridgerKind } = require('./veridger-sdk.js');",
    "veridgerKind('UNIT');"];
  const numbered = `veridgerCase('${one}', () => {})`;
  // each source, and for one of TypeScript the same without its types
  const sources = [
    [`const s = \`\${test('in a template', ${numbered})}\`;`],
    [`const s = \`a \${\`b \${describe('S', () => { it('deep in templates', ${numbered}); })}\`}\`;`],
    [`test('after its options', { timeout: 60000 }, ${numbered});`],
    [`const options = { timeout: 60000 };\ntest('after named options', options, ${numbered});`],
    [`describe('S', () => { it('a', ${numbered}); for (const x of [1]) { it('b', () => {}); } });`],
    [`describe('S', () => it('of an expression', ${numbered}));`],
    [`test('p', (t) => t.test('of an expression', ${numbered}));`],
    [`test('p', async function (t) { await t.test('s', ${numbered}); await t.test('u', () => {}); });`],
    [`describe('S', ((body) => body)(() => { it('in a wrapped suite', ${numbered}); }));`],
    [`test('no number of a test', () => String('${one}'));`],
    ["test('options that come too late', () => {}, { skip: true });"],
    ["describe('S', { todo: true }, () => { it('to be done with its suite', () => {}); });"],
    ["describe({ todo: true }, () => { it('in a suite without a title', () => {}); });", null, '<anonymous>'],
    ["const a = { as: 4, satisfies: 2 };\nconst b = a.as\n/ 2; const c = '/';\nconst d = a.satisfies\n/ 2; const e = '/';\ntest('after divisions', () => {});"],
    [`describe('S', (): (() => void) => { it('a', ${numbered}); return () => {}; });`,
      `describe('S', () => { it('a', ${numbered}); return () => {}; });`],
    [`describe('S', function (): { a: number } { it('a', ${numbered}); return { a: 1 }; });`,
      `describe('S', function () { it('a', ${numbered}); return { a: 1 }; });`],
    [`test('p', async (t): Promise<{ a: () => void }> => { await t.test('s', ${numbered}); return { a() {} }; });`,
      `test('p', async (t) => { await t.test('s', ${numbered}); return { a() {} }; });`],
    [`describe('S', function (): void { it('a', ${numbered}); });`, `describe('S', function () { it('a', ${numbered}); });`],
    [`test<{ a: number }>('with type arguments', ${numbered});`, `test('with type arguments', ${numbered});`]
  ];
  const files = sources.map(([source, erased], index) => writeFile(root, `case${index}.js`, [...head, erased || source]));
  const ran = rawNodeTests(root, files, { args: ['--test'] });
  sources.forEach(([source, erased, untitled], index) => {
    const read = discover.discoverFiles([writeFile(root, `read/case${index}.test.${erased ? 'ts' : 'js'}`, [...head, source])],
      { projectRoot: root, framework: 'node-test' });
    const note = `${files[index]}.ran`;
    const numbers = new Map(fs.existsSync(note) ? readNdjson(note) : []);
    const expected = ran.filter(({ file, hasTests }) => file === `case${index}.js` && !hasTests).map(({ titles, isMarked }) => ({
      name: [`read/case${index}.test.${erased ? 'ts' : 'js'}`, ...titles.filter((title) => title !== untitled)].join(' > '),
      caseIds: numbers.get(titles[titles.length - 1]) || [], disabled: isMarked
    }));
    assert.ok(expected.length > 0, source);
    assert.deepStrictEqual(read.map(({ name, caseIds, disabled }) => ({ name, caseIds: [...caseIds], disabled })), expected, source);
  });
}));

test('a source that cannot be read is refused with its line, and never read in part', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8120', () => {
  assertRefusals([
    ["test('a', () => {", /line 2: the '\{' is never closed/], ["test('a', () => {}));", /line 2: the '\)' closes no bracket that is open/],
    ["test('a', () => {]);", /line 2: the ']' closes no bracket that is open/],
    ["const a = 'b;\ntest('a', () => {});", /line 2: a text is never closed/],
    ['const a = 1;\nconst b = `c;', /line 3: a template is never closed/], ['const b = `${c`;', /line 2: a template is never closed/],
    ['const b = `${c', /line 2: an expression in braces is never closed/], ['const a = /b;\n', /line 2: a regular expression is never closed/],
    ["/* test('a', () => {});", /line 2: a comment is never closed/]
  ], (source) => testsOfSource('unreadable', source));
  // code that starts in the middle of an expression is told as any other, whatever is missing before it
  const root = newProject('unreadable');
  for (const [source, expected] of [
    [".require('./veridger-sdk.js')", /^a\.test\.js:1: the SDK must be used by the names of its functions/],
    ['= sdk.veridgerCase', /^a\.test\.js:1: veridgerCase must keep its name/],
    ["\uFEFF\nconst n = sdk.veridgerCase;", /^a\.test\.js:2: veridgerCase must keep its name/]
  ]) {
    const { problems } = discover.discoverInSource(source, 'a.test.js', { projectRoot: root });
    assert.strictEqual(problems.length, 1, source);
    assert.match(problems[0].text, expected);
  }
}));

test('a large source with a problem on every other line is read once and not once for each problem', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8121', () => {
  // with the lines counted from the start for each problem, or the brackets looked for from there, this takes most of an hour
  const uses = 20000;
  const line = `s[k];\n// ${'x'.repeat(85)}\n`;
  assert.throws(() => testsOfSource('many-problems', `const s = require('./veridger-sdk.js');\n${line.repeat(uses)}`),
    (err) => err.message.includes(`src/probe.test.ts:${1 + 2 * uses}: a function of the SDK`));
  assert.deepStrictEqual(titlesOfSource('many-uses',
    `const s = require('./veridger-sdk.js');\ntest('uses them', () => {\n${'s[k];\n'.repeat(10 * uses)}});\n`), ['uses them']);
}));

test('the kind is one call at the top of the file, and every other way is refused', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6833', () => {
  const kindOf = (source) => {
    const root = newProject('kind-forms');
    return discover.discoverFiles([writeFile(root, 'k.test.js', source)], { projectRoot: root, framework: 'jest' })[0].kind;
  };
  const rest = "\ntest('t', () => {});\n";
  for (const source of [
    "veridgerKind('UNIT')", "'use strict';\nconst sdk = require('./sdk');\nsdk.veridgerKind('UNIT');", 'veridgerKind(("UNIT"));',
    "import { veridgerKind } from './sdk'\nveridgerKind('UNIT')\n", "#!/usr/bin/env node\nveridgerKind('UNIT');",
    "function helper() { return 1; }\nveridgerKind('UNIT');", "if (a) { run(); } veridgerKind('UNIT');", "function test(name) {}\nveridgerKind('UNIT');"
  ]) {
    assert.strictEqual(kindOf(source + rest), 'UNIT', source);
  }
  const place = /statement of its own at the top of the file/;
  assertRefusals([
    ["", /k\.test\.js: the kind of its tests is missing/], ["veridgerKind('UNIT');\nveridgerKind('UNIT');", /called twice/],
    ["veridgerKind('UNIT');\nveridgerKind('INT');", /called twice/], ["if (ci) veridgerKind('UNIT');", place],
    ["if (ci) { veridgerKind('UNIT'); }", place], ["ci && veridgerKind('UNIT');", place], ["if (a) run(); else veridgerKind('UNIT');", place],
    ["label: veridgerKind('UNIT');", place], ["if (ci) label: veridgerKind('UNIT');", place], ["for (;;) label: veridgerKind('UNIT');", place],
    ["if (a) run(); else one: two: veridgerKind('UNIT');", place], ["while (a) veridgerKind('UNIT');", place],
    ["const s = `${veridgerKind('UNIT')}`;", place], ["veridgerKind('UNIT');\nconst s = `${veridgerKind('INT')}`;", place],
    ["function set() { veridgerKind('UNIT'); }", place], ["test('first', () => {});\nveridgerKind('UNIT');", place],
    ["veridgerKind(KIND);", /written in the call as a text/], ["veridgerKind();", /written in the call as a text/],
    ["veridgerKind('UNIT', 'INT');", /written in the call as a text/], ["veridgerKind(['UNIT']);", /written in the call as a text/],
    ["veridgerKind('unit');", /the code of a test case kind/], ["import { veridgerKind as kind } from './sdk';\nkind('UNIT');", /must keep its name/]
  ], (source) => kindOf(source + rest));
  // a file without tests needs no kind
  const root = newProject('kind-none');
  assert.deepStrictEqual(discover.discoverFiles([writeFile(root, 'none.test.js', 'run();\n')], { projectRoot: root }), []);
}));

test('the Vitest reporter refuses a Vitest below 4 and names the versions it supports', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8391', () => {
  const resultsOut = path.join(newProject('vitest-old'), 'results.ndjson');
  for (const version of ['2.1.9', '3.2.7']) {
    assert.throws(() => new VeridgerVitestReporter({ resultsOut }).onInit({ version, config: {} }),
      { message: `veridger-vitest-reporter: Vitest ${version} is not supported. The reporter supports Vitest 4 and 5.` });
  }
  for (const version of ['4.1.12', '5.1.2']) {
    new VeridgerVitestReporter({ resultsOut }).onInit({ version, config: {} });
  }
  // a reporter that is asked for no file does nothing, with any version
  new VeridgerVitestReporter({}).onInit({ version: '3.2.7', config: {} });
}));

test('the sources of the contract vectors give the same tests in discovery and in every reporter', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6834', () => {
  const named = (tests) => Array.from(tests).map((row) => ({ name: row.name, kind: row.case_kind || row.kind, caseIds: row.case_ids || row.caseIds }));
  assert.ok(VECTORS.sources.js.length > 0);
  VECTORS.sources.js.forEach((entry, index) => {
    const root = newProject(`vector-${index}`);
    const files = writeVectorFiles(root, entry);
    assert.deepStrictEqual(named(discover.discoverFiles(files, { projectRoot: root })), entry.tests, entry.name);

    const ran = files.map((file) => [file, runWithGlobals(file)]);
    const numbers = entry.tests.flatMap((expected) => expected.caseIds);
    const runs = [
      ['jest', () => runJest(root, ran.map(([file, tests]) => [file, tests.map((titles) => jestResult(titles, 'passed'))]))],
      ['vitest', () => runVitest(root, ran.map(([moduleId, tests]) => vitestModule({ moduleId, children: tests.map((titles) => titles.slice(0, -1)
        .reduceRight((child, suite) => ({ suite, children: [child] }), { test: titles[titles.length - 1], state: 'passed' })) })))],
      ['node', () => runNodeEvents(root, ran.flatMap(([file, tests]) => tests.flatMap((titles) => [
        ...titles.map((name, nesting) => nodeEvent('start', file, nesting, name)),
        nodeEvent('pass', file, titles.length - 1, titles[titles.length - 1])])))]
    ];
    for (const [runner, run] of runs) {
      const { tests, results } = run();
      assert.deepStrictEqual(named(tests.values()), entry.tests, `${runner}: ${entry.name}`);
      assert.deepStrictEqual(Array.from(results.keys()), numbers, `${runner}: ${entry.name}`);
    }
  });
}));

test('what the contract refuses is refused with every place named, by discovery and by a run, and nothing is written', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6835', () => {
  const { js } = VECTORS.sources.refused;
  assert.ok(js.length > 0);
  js.forEach((entry, index) => {
    const root = newProject(`refused-${index}`);
    const files = writeVectorFiles(root, entry);
    const out = path.join(root, 'out', 'static.ndjson');
    const namesAll = (text) => entry.mentions.every((mention) => text.includes(mention));
    assert.throws(() => discover.runCli([`--out=${out}`, `--root=${root}`, ...files], 'jest'), (err) => namesAll(err.message), entry.why);
    assert.strictEqual(fs.existsSync(out), false, entry.why);

    // the tests of the run pass; only the end of the process tells that the manifest is missing
    const { tests, results, said, exitCode, reporter } = runJest(root, files.map((file) => {
      const declared = discover.loadFileTests(file, { projectRoot: root, framework: 'jest' }).tests.map((found) => found.titles);
      return [file, (declared.length > 0 ? declared : [['adds']]).map((titles) => jestResult(titles, 'passed'))];
    }));
    assert.strictEqual(tests, null, entry.why);
    assert.strictEqual(results, null, entry.why);
    assert.ok(namesAll(said), `${entry.why}: ${said}`);
    assert.strictEqual(exitCode, 1, entry.why);
    assert.ok(namesAll(reporter.getLastError().message), entry.why);
  });
}));

test('a missing kind stops the manifest alone, and an output that cannot be written ends the process with a failure', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6836', () => {
  const root = newProject('kind-results-only');
  const file = writeFile(root, 'a.test.js', `test('a', veridgerCase('${caseNo(1)}', () => {}));\n`);
  const files = [[file, [jestResult(['a'], 'passed')]]];
  const onlyResults = runJest(root, files, { manifestOut: null });
  assert.strictEqual(onlyResults.results.get(caseNo(1)).outcome, 'PASS');
  assert.strictEqual(onlyResults.exitCode, undefined);
  const both = runJest(root, files);
  assert.deepStrictEqual([both.tests, both.results, both.exitCode], [null, null, 1]);

  writeFile(root, 'a.test.js', `veridgerKind('UNIT');\ntest('a', veridgerCase('${caseNo(1)}', () => {}));\n`);
  const unwritable = runJest(root, files, { manifestOut: path.join(root, 'NUL.ndjson') });
  assert.strictEqual(unwritable.exitCode, 1);
  assert.match(unwritable.said, /reserved device name/);

  // a source that cannot be read is no reason to call the tests failed, but the manifest would lose what it declares
  const unread = runJest(root, [[root, [jestResult(['a'], 'passed')]]]);
  assert.deepStrictEqual([unread.tests, unread.exitCode], [null, 1]);
  assert.match(unread.said, /not a regular file/);

  // a reporter that writes nothing says nothing
  const dormant = observed(() => {
    const reporter = new VeridgerJestReporter({ rootDir: root }, {});
    reporter.onRunStart();
    reporter.onTestFileResult(null, { testFilePath: root, testResults: [jestResult(['a'], 'passed')] });
    reporter.onRunComplete();
    return reporter.getLastError();
  });
  assert.deepStrictEqual([dormant.result, dormant.said, dormant.exitCode], [undefined, '', undefined]);
}));

test('one number belongs to one test, and two tests with one name cannot have one', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6837', () => {
  const one = caseNo(1);
  assert.throws(() => testsOfSource('twice', `test('a', veridgerCase('${one}', () => {}));\ntest('b', veridgerCase(['${caseNo(2)}', '${one}'], () => {}));\n`),
    (err) => err.message.includes(one) && err.message.includes('probe.test.ts > a and src/probe.test.ts > b'));
  for (const other of [`veridgerCase('${one}', () => {})`, `veridgerCase('${caseNo(2)}', () => {})`, '() => {}']) {
    assert.throws(() => testsOfSource('same-name', `test('a', veridgerCase('${one}', () => {}));\ntest('a', ${other});\n`),
      /probe\.test\.ts > a: two tests of the file have this name/, other);
  }
  // without a number two tests of one name are listed once, and are off only when both are
  const unnumbered = testsOfSource('same-name', "test('a', () => {});\ntest.skip('a', () => {});\ntest.skip('b', () => {});\n");
  assert.deepStrictEqual(unnumbered.map(({ title, disabled }) => [title, disabled]), [['a', false], ['b', true]]);
}));

test('a test that a shared function registers in several suites is one test, and each suite is a part of its result', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6838', () => {
  const root = newProject('shared-tests');
  const file = writeFile(root, 'store.test.js', [
    "veridgerKind('UNIT');",
    'function storeContract(open) {',
    `  test('round trips', veridgerCase('${caseNo(1)}', () => {}));`,
    `  describe('when empty', () => { it.each([1])('reads %i', veridgerCase('${caseNo(2)}', () => {})); });`,
    '}',
    `const quick = () => test('is quick', veridgerCase('${caseNo(3)}', () => {}));`,
    "describe('Disk', () => { storeContract(disk); quick(); });",
    "describe('Memory', () => { storeContract(memory); });",
    'for (const store of stores) {',
    `  describe(store.name, () => { test('closes', veridgerCase('${caseNo(4)}', () => {})); });`,
    '}',
    "test('round trips again', () => {});"
  ]);
  const row = (titles, status = 'passed') => jestResult(titles, status, status === 'failed' ? { failureMessages: ['lost'] } : {});
  const { tests, results } = runJest(root, [[file, [
    row(['Disk', 'round trips']), row(['Disk', 'when empty', 'reads 1']), row(['Disk', 'is quick']),
    row(['Memory', 'round trips'], 'failed'), row(['Memory', 'when empty', 'reads 1']),
    row(['disk', 'closes']), row(['memory', 'closes']), row(['round trips again']), row(['Memory', 'other'])
  ]]]);
  const statics = discover.discoverFiles([file], { projectRoot: root, framework: 'jest' }).map((found) => found.name);
  assert.deepStrictEqual(statics, ['round trips', 'when empty > reads %i', 'is quick', 'closes', 'round trips again']
    .map((name) => `store.test.js > ${name}`));
  assert.deepStrictEqual(Array.from(tests.keys()).sort(), [...statics, 'store.test.js > Memory > other'].sort());
  const { outcome, message, part_count: count, parts } = results.get(caseNo(1));
  assert.deepStrictEqual([outcome, message, count], ['FAIL', 'lost', 2]);
  assert.deepStrictEqual(parts, [
    { name: 'Memory > round trips', outcome: 'FAIL', message: 'lost' }, { name: 'Disk > round trips', outcome: 'PASS' }
  ]);
  assert.strictEqual(results.get(caseNo(2)).part_count, 2);
  assert.strictEqual(results.get(caseNo(3)).part_count, undefined);
  assert.deepStrictEqual(results.get(caseNo(4)).parts.map((part) => part.name), ['disk > closes', 'memory > closes']);

  // a run that leaves the test out does not turn it off: only its source does
  for (const [ofMemory, outcome] of [['passed', 'PASS'], ['pending', 'SKIP']]) {
    const run = runJest(root, [[file, [row(['Disk', 'round trips'], 'pending'), row(['Memory', 'round trips'], ofMemory)]]]);
    assert.strictEqual(run.tests.get('store.test.js > round trips').disabled, undefined, ofMemory);
    assert.strictEqual(run.results.get(caseNo(1)).outcome, outcome);
  }

  // a run that two numbered tests may have made is no guess
  const unclear = writeFile(root, 'unclear.test.js', [
    "veridgerKind('UNIT');",
    `function a() { it.each([1])('x %s', veridgerCase('${caseNo(1)}', () => {})); }`,
    `function b() { it.each([1])('%s y', veridgerCase('${caseNo(2)}', () => {})); }`
  ]);
  const refused = runJest(root, [[unclear, [row(['S', 'x 1']), row(['S', '1 y']), row(['S', 'x y'])]]]);
  assert.strictEqual(refused.tests, null);
  assert.match(refused.said, /S > x y: this run may belong to .*x %s or to .*%s y/);
}));

test('the node:test reporter collects leaf events, skips the suites around them and keeps the files apart', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6839', () => {
  const root = newProject('node-rep');
  const file = writeFile(root, 'test/math.test.js', ["veridgerKind('UNIT');", "describe('Math', () => {",
    ...['adds', 'fails assertion', 'skipped case'].map((title, index) => `  test('${title}', veridgerCase('${caseNo(index + 1)}', () => {}));`), '});']);
  const { tests, results } = runNodeEvents(root, [
    nodeEvent('start', file, 0, 'Math'),
    nodeEvent('start', file, 1, 'adds'),
    nodeEvent('pass', file, 1, 'adds', { details: { duration_ms: 4.2 } }),
    nodeEvent('start', file, 1, 'fails assertion'),
    nodeEvent('fail', file, 1, 'fails assertion', { details: { duration_ms: 1.5, error: { code: 'ERR_ASSERTION', message: 'expected 2 to equal 3' } } }),
    nodeEvent('start', file, 1, 'skipped case'),
    nodeEvent('pass', file, 1, 'skipped case', { skip: 'pending' }),
    nodeEvent('fail', file, 0, 'Math')
  ]);
  assert.strictEqual(tests.size, 3);
  assert.deepStrictEqual(Array.from(results.values()).map((r) => [r.outcome, r.durationMs, r.message]),
    [['PASS', 4, null], ['FAIL', 2, 'expected 2 to equal 3'], ['SKIP', null, 'pending']]);
  assert.strictEqual(tests.get('test/math.test.js > Math > skipped case').disabled, false, 'it decided to skip while it ran');
  assert.strictEqual(tests.get('test/math.test.js > Math > adds').path, 'test/math.test.js');

  // Parallel test files interleaving events must keep independent nesting stacks
  const alpha = writeFile(root, 'test/alpha.test.js', "veridgerKind('UNIT');\n");
  const beta = writeFile(root, 'test/beta.test.js', "veridgerKind('UNIT');\n");
  const parallel = runNodeEvents(root, [
    nodeEvent('start', alpha, 0, 'Alpha'), nodeEvent('start', beta, 0, 'Beta'),
    nodeEvent('start', alpha, 1, 'case A'), nodeEvent('start', beta, 1, 'case B'),
    nodeEvent('pass', alpha, 1, 'case A'), nodeEvent('pass', beta, 1, 'case B'),
    nodeEvent('pass', alpha, 0, 'Alpha'), nodeEvent('pass', beta, 0, 'Beta')
  ]);
  assert.deepStrictEqual(Array.from(parallel.tests.keys()), ['test/alpha.test.js > Alpha > case A', 'test/beta.test.js > Beta > case B']);
}));

test('the parser of discovery handles options, arrow bodies, nested objects, templates and subtests', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6840', () => {
  const root = newProject('lexer-edge-proj');
  writeFile(root, 'tests/edge_test.js', [
    '\uFEFFconst test = require(\'node:test\');',
    'const { veridgerCase, veridgerKind } = require(\'./veridger-sdk.js\');',
    'veridgerKind(\'UNIT\');',
    'const fakeRegex = /test("not a test")/;',
    'const ratio = 10 / 2;',
    'const tricky = `${"}" + `it("INJECTED_FAKE", () => {})`}`;',
    'test(\'active with skip in body\', () => { const opts = { skip: true }; return opts; });',
    'test(\'empty skip string\', { skip: \'\' }, () => {});',
    'test(\'skipped\', { skip: true }, () => {});',
    'test(\'later\', { todo: \'later\' }, () => {});',
    'describe(\'SuiteOpts\', { timeout: 5000 }, () => {',
    '  it(\'child\', () => {});',
    '});',
    'describe(\'SkippedSuite\', { skip: true }, () => {',
    '  it(\'disabled child\', () => {});',
    '});',
    'test(\'outer parent\', async (t) => {',
    '  await t.test(\'inner child\', () => {});',
    `  await t.test('inner numbered', veridgerCase('${caseNo(1)}', () => {}));`,
    '});',
    `test('numbered parent', veridgerCase('${caseNo(2)}', async (t) => {`,
    '  await t.test(\'first step\', () => {});',
    '}));'
  ]);
  const discovered = discover.discoverFiles([path.join(root, 'tests')], { projectRoot: root, framework: 'node-test' });
  assert.deepStrictEqual(discovered.map(({ name, caseIds, disabled }) => [name.slice('tests/edge_test.js > '.length), caseIds.join(), disabled]), [
    ['active with skip in body', '', false], ['empty skip string', '', false], ['skipped', '', true], ['later', '', true],
    ['SuiteOpts > child', '', false], ['SkippedSuite > disabled child', '', true],
    ['outer parent > inner child', '', false], ['outer parent > inner numbered', caseNo(1), false], ['numbered parent', caseNo(2), false]
  ]);
  assert.throws(() => testsOfSource('two-levels', `test('p', veridgerCase('${caseNo(1)}', async (t) => {\n  await t.test('s', veridgerCase('${caseNo(2)}', () => {}));\n}));\n`),
    /p: a test with a number has a subtest with a number/);
}));

test('the subtests of a node:test test that the source does not show as tests are parts of its result', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6841', () => {
  const root = newProject('node-subtests');
  const file = writeFile(root, 's.test.js', [
    "veridgerKind('UNIT');",
    `test('rows', veridgerCase('${caseNo(1)}', async (t) => { for (const r of rows) { await t.test(r.name, () => {}); } }));`,
    `test('alone', veridgerCase('${caseNo(2)}', async (t) => { await t.test('step', () => {}); }));`,
    "test('open', async (t) => { for (const r of rows) { await t.test(r.name, () => {}); } });"
  ]);
  const failure = { details: { error: { code: 'ERR_ASSERTION', message: 'row b broke' } } };
  const rollup = { details: { error: { failureType: 'subtestsFailed', message: '1 subtest failed' } } };
  const { tests, results } = runNodeEvents(root, [
    nodeEvent('start', file, 0, 'rows'), nodeEvent('start', file, 1, 'a'), nodeEvent('pass', file, 1, 'a'),
    nodeEvent('start', file, 1, 'b'), nodeEvent('start', file, 2, 'deep'), nodeEvent('fail', file, 2, 'deep', failure),
    nodeEvent('fail', file, 1, 'b', rollup), nodeEvent('fail', file, 0, 'rows', rollup),
    nodeEvent('start', file, 0, 'alone'), nodeEvent('start', file, 1, 'step'), nodeEvent('pass', file, 1, 'step'),
    nodeEvent('fail', file, 0, 'alone', { details: { error: { code: 'ERR_ASSERTION', message: 'after the step' } } }),
    nodeEvent('start', file, 0, 'open'), nodeEvent('start', file, 1, 'x'), nodeEvent('pass', file, 1, 'x'), nodeEvent('pass', file, 0, 'open')
  ]);
  assert.deepStrictEqual(Array.from(tests.keys()), ['s.test.js > rows', 's.test.js > alone', 's.test.js > open']);
  const partsOf = (number) => results.get(caseNo(number)).parts.map((part) => [part.name, part.outcome, part.message]);
  assert.strictEqual(results.get(caseNo(1)).outcome, 'FAIL');
  assert.deepStrictEqual(partsOf(1), [['rows > b > deep', 'FAIL', 'row b broke'], ['rows > a', 'PASS', null]]);
  assert.deepStrictEqual(partsOf(2), [['alone', 'FAIL', 'after the step'], ['alone > step', 'PASS', null]]);
}));

test('a real node --test run with the reporter: numbers, subtests, hook failures, a file that crashes, and the exit code', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6842', () => {
  const root = newProject('real-node-test');
  const sdkPath = path.resolve(__dirname, 'veridger-sdk.js').replace(/\\/g, '/');
  const reporterUrl = url.pathToFileURL(path.resolve(__dirname, 'veridger-node-reporter.js')).href;
  const head = (kind = "veridgerKind('UNIT');") => [
    "const { test, describe, it, after } = require('node:test');",
    "const assert = require('node:assert');",
    `const { veridgerCase, veridgerKind } = require('${sdkPath}');`,
    kind
  ];
  const run = (...files) => {
    const out = path.join(root, `out-${files.map((file) => path.basename(file, '.test.js')).join('-')}`);
    const proc = childProcess.spawnSync(process.execPath, ['--test', `--test-reporter=${reporterUrl}`, ...files], {
      cwd: root, encoding: 'utf8',
      env: {
        ...process.env, NODE_TEST_CONTEXT: undefined, VERIDGER_PROJECT_ROOT: root, VERIDGER_SUITE: 'node-suite', VERIDGER_VARIANT: 'local',
        VERIDGER_MANIFEST_OUT: path.join(out, 'm.ndjson'), VERIDGER_RESULTS_OUT: path.join(out, 'r.ndjson')
      }
    });
    const read = (name) => (fs.existsSync(path.join(out, name)) ? readNdjson(path.join(out, name)) : null);
    return { status: proc.status, stderr: proc.stderr, manifest: read('m.ndjson'), results: read('r.ndjson') };
  };

  const passing = writeFile(root, 'test/passing.test.js', [...head(),
    `test('adds', veridgerCase('${caseNo(1)}', () => { assert.strictEqual(1 + 1, 2); }));`,
    "test('outer parent', async (t) => {",
    `  await t.test('inner child', veridgerCase('${caseNo(2)}', () => {}));`,
    '});'
  ]);
  const hook = writeFile(root, 'test/hook.test.js', [...head(),
    "describe('HookSuite', () => {",
    `  it('passes leaf', veridgerCase('${caseNo(3)}', () => { assert.ok(true); }));`,
    "  after(() => { throw new Error('teardown explosion'); });",
    '});',
    `test('beside the suite', veridgerCase('${caseNo(4)}', () => {}));`
  ]);
  const crash = writeFile(root, 'test/crash.test.js', [...head(),
    "throw new Error('second file load crash');", `test('never runs', veridgerCase('${caseNo(5)}', () => {}));`]);
  const all = run(passing, hook, crash);
  assert.strictEqual(all.status, 1, all.stderr);
  assert.deepStrictEqual(all.manifest[0], {
    format_version: 3, kind: 'header', tool: 'veridger-node-reporter', tool_version: BUILD_VERSION, suite: 'node-suite', variant: 'local'
  });
  const byName = (one, other) => (one.name < other.name ? -1 : 1);
  const statics = discover.discoverFiles([passing, hook, crash], { projectRoot: root, framework: 'node-test' });
  assert.deepStrictEqual(all.manifest.slice(1).map((row) => ({ name: row.name, ids: row.case_ids })).sort(byName),
    statics.map(({ name, caseIds }) => ({ name, ids: caseIds })).sort(byName), 'a run lists the tests of the static discovery');
  const byCase = new Map(all.results.slice(1).map((row) => [row.case_id, row]));
  assert.deepStrictEqual([1, 2, 3, 4, 5].map((number) => byCase.get(caseNo(number)).outcome), ['PASS', 'PASS', 'ERROR', 'PASS', 'ERROR']);
  // a hook that fails after a passing test never leaves a clean pass
  assert.strictEqual(byCase.get(caseNo(3)).message, 'teardown explosion');
  assert.deepStrictEqual(byCase.get(caseNo(3)).parts.map(({ name, outcome }) => [name, outcome]),
    [['(outside the test)', 'ERROR'], ['HookSuite > passes leaf', 'PASS']]);

  assert.strictEqual(run(passing).status, 0);
  // a test without a number has no result, but the run fails with it as before
  const unnumbered = run(writeFile(root, 'test/unnumbered.test.js', [...head(), "test('fails', () => { assert.fail('no'); });"]));
  assert.strictEqual(unnumbered.status, 1);
  assert.strictEqual(unnumbered.results.length, 1, 'the header alone');
  assert.match(unnumbered.stderr, /1 of 1 tests have no test case number/);
  // every test passes, and still the process says that there is no manifest
  const kindless = run(writeFile(root, 'test/kindless.test.js', [...head(''), "test('passes', () => {});"]));
  assert.deepStrictEqual([kindless.status, kindless.manifest, kindless.results], [1, null, null]);
  assert.match(kindless.stderr, /test\/kindless\.test\.js: the kind of its tests is missing/);
}));

test('a failure in a hook reaches every test around which it stands, in each reporter, and never a flaky pass', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6843', () => {
  const root = newProject('hooks');
  const file = writeFile(root, 'src/hooky.test.js', [
    "veridgerKind('UNIT');",
    "describe('Hooky', () => {",
    `  test('passes leaf', veridgerCase('${caseNo(1)}', () => {}));`,
    `  test('fails leaf', veridgerCase('${caseNo(2)}', () => {}));`,
    `  test.skip('off', veridgerCase('${caseNo(3)}', () => {}));`,
    '});',
    `test('outside', veridgerCase('${caseNo(4)}', () => {}));`
  ]);
  const outcomes = (results) => [1, 2, 3, 4].map((number) => (results.get(caseNo(number)) || { outcome: null }).outcome);
  const ofSuite = ['ERROR', 'ERROR', null, 'PASS'];
  const ofFile = ['ERROR', 'ERROR', null, 'ERROR'];
  const leafFailure = { message: 'leaf bad' };

  const node = runNodeEvents(root, [
    nodeEvent('start', file, 0, 'Hooky'), nodeEvent('start', file, 1, 'passes leaf'), nodeEvent('pass', file, 1, 'passes leaf'),
    nodeEvent('start', file, 1, 'fails leaf'),
    nodeEvent('fail', file, 1, 'fails leaf', { details: { error: { code: 'ERR_ASSERTION', ...leafFailure } } }),
    nodeEvent('start', file, 1, 'off'), nodeEvent('pass', file, 1, 'off', { skip: true }),
    nodeEvent('fail', file, 0, 'Hooky', { details: { error: { failureType: 'hookFailed', message: 'after hook boom' } } }),
    nodeEvent('start', file, 0, 'outside'), nodeEvent('pass', file, 0, 'outside')
  ]);
  assert.deepStrictEqual(outcomes(node.results), ofSuite);
  assert.strictEqual(node.results.get(caseNo(1)).message, 'after hook boom');
  assert.strictEqual(node.results.get(caseNo(1)).flaky, false);

  const jest = runJest(root, [[file, [
    jestResult(['Hooky', 'passes leaf'], 'passed'), jestResult(['Hooky', 'fails leaf'], 'failed', { failureMessages: ['leaf bad'] }),
    jestResult(['Hooky', 'off'], 'pending'), jestResult(['outside'], 'passed')
  ], { testExecError: { message: 'afterAll teardown failed' } }]]);
  assert.deepStrictEqual(outcomes(jest.results), ofFile);
  assert.strictEqual(jest.results.get(caseNo(4)).message, 'afterAll teardown failed');

  const children = (errors) => [
    { suite: 'Hooky', errors, children: [{ test: 'passes leaf', state: 'passed' }, { test: 'fails leaf', state: 'failed', errors: [leafFailure] },
      { test: 'off', state: 'skipped', mode: 'skip' }] },
    { test: 'outside', state: 'passed' }
  ];
  const suiteFailed = runVitest(root, [vitestModule({ moduleId: file, children: children([{ message: 'suite boom' }]) })]);
  assert.deepStrictEqual(outcomes(suiteFailed.results), ofSuite);
  const moduleFailed = runVitest(root, [vitestModule({ moduleId: file, errors: [{ message: 'module boom' }], children: children([]) })]);
  assert.deepStrictEqual(outcomes(moduleFailed.results), ofFile);
  // a module that failed before any test was collected (an import error): its tests are ERRORs, not missing
  const missing = runVitest(root, [vitestModule({ moduleId: file, errors: [{ message: 'Cannot find module ./missing' }], children: [] })]);
  assert.deepStrictEqual(outcomes(missing.results), ['ERROR', 'ERROR', null, 'ERROR']);
  assert.strictEqual(missing.tests.get('src/hooky.test.js > Hooky > off').disabled, true);
  assert.strictEqual(missing.results.get(caseNo(1)).message, 'Cannot find module ./missing');
  // node:test reports a skipped suite alone
  const skipped = runNodeEvents(root, [nodeEvent('start', file, 0, 'Hooky'),
    nodeEvent('pass', file, 0, 'Hooky', { skip: 'not here', details: { type: 'suite' } })]);
  assert.deepStrictEqual(outcomes(skipped.results), ['SKIP', 'SKIP', null, null]);
}));

test('a Vitest module, suite or run that failed outside its tests is an ERROR, with or without an error of its own', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6844', () => {
  const root = newProject('vitest-states');
  const moduleId = writeFile(root, 'src/s.spec.js', [
    "veridgerKind('UNIT');", `test('t', veridgerCase('${caseNo(1)}', () => {}));`,
    `describe('S', () => { test('t', veridgerCase('${caseNo(2)}', () => {})); describe('In', () => { test('t', veridgerCase('${caseNo(3)}', () => {})); }); });`
  ]);
  const outcomes = (spec, unhandled, reason) => {
    const { results, said } = runVitest(root, spec === null ? [] : [vitestModule({ moduleId, relativeModuleId: 'src/s.spec.js', ...spec })],
      unhandled, reason);
    return { said, rows: Array.from(results.values()).map((r) => [r.case_id, r.outcome, r.message]) };
  };
  const passing = { test: 't', state: 'passed' };
  const silent = 'failed without an error (a hook, the setup or the module itself)';
  const everyTest = [1, 2, 3].map((number) => [caseNo(number), 'ERROR', silent]);
  assert.deepStrictEqual(outcomes({ state: 'failed', children: [passing] }).rows, everyTest);
  const inner = { suite: 'In', state: 'failed', children: [passing] };
  assert.deepStrictEqual(outcomes({ state: 'failed', children: [passing, { suite: 'S', state: 'failed', children: [passing, inner] }] }).rows,
    [[caseNo(1), 'PASS', undefined], [caseNo(2), 'PASS', undefined], [caseNo(3), 'ERROR', silent]],
    'only the innermost failed suite is not explained by another');
  const failing = { suite: 'S', state: 'failed', children: [{ test: 't', state: 'failed', errors: [{ message: 'no' }] }] };
  assert.deepStrictEqual(outcomes({ state: 'failed', children: [failing] }).rows, [[caseNo(2), 'FAIL', 'no']],
    'a failed test explains its suite and its module');
  assert.deepStrictEqual(outcomes({ state: 'failed', children: [] }).rows, everyTest);
  assert.deepStrictEqual(outcomes({ children: [passing] }, [new Error('unhandled boom')]).rows, [[caseNo(1), 'ERROR', 'unhandled boom']]);
  const empty = outcomes(null, [], 'failed');
  assert.deepStrictEqual(empty.rows, []);
  assert.match(empty.said, /reaches no test with a number.*failed without an error/, 'a failed run without a test is said');
  assert.deepStrictEqual(outcomes({ children: [passing] }).rows, [[caseNo(1), 'PASS', undefined]]);
  for (const error of [{}, { cause: 'x' }, null, undefined]) {
    const [[, outcome, message]] = outcomes({ children: [passing], errors: [error] }).rows;
    assert.strictEqual(outcome, 'ERROR');
    assert.ok(message.length > 0 && !message.includes('[object'), message);
  }

}));

test('a test that its source turns off is in the manifest alone, and one that skips while it runs keeps its result', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6845', () => {
  const root = newProject('off-or-skipped');
  const file = writeFile(root, 'a.test.js', ["veridgerKind('UNIT');", `test.skip('off', veridgerCase('${caseNo(1)}', () => {}));`,
    `test('skips', veridgerCase('${caseNo(2)}', () => {}));`, `test('hooked', veridgerCase('${caseNo(3)}', () => {}));`]);
  const hook = { message: 'teardown boom' };
  for (const [runner, { tests, results }] of Object.entries({
    jest: runJest(root, [[file, [jestResult(['off'], 'pending'), jestResult(['skips'], 'pending'), jestResult(['hooked'], 'passed')], { testExecError: hook }]]),
    vitest: runVitest(root, [vitestModule({ moduleId: file, errors: [hook], children: [{ test: 'off', state: 'skipped', mode: 'skip' },
      { test: 'skips', state: 'skipped' }, { test: 'hooked', state: 'passed' }] })]),
    node: runNodeEvents(root, [nodeEvent('pass', file, 0, 'off', { skip: true }), nodeEvent('pass', file, 0, 'skips', { skip: 'no network' }),
      nodeEvent('pass', file, 0, 'hooked'), nodeEvent('fail', file, 0, file, { details: { error: hook } })])
  })) {
    assert.deepStrictEqual(Array.from(tests.values()).map((row) => row.disabled === true), [true, false, false], runner);
    assert.deepStrictEqual(Array.from(results, ([caseId, { outcome }]) => [caseId, outcome]), [[caseNo(2), 'SKIP'], [caseNo(3), 'ERROR']], runner);
    for (const { name, disabled, outcome, resultLine } of VECTORS.switchedOff.tests) {
      const [title, number] = disabled ? ['off', 1] : ['skips', 2];
      assert.strictEqual(tests.get(`a.test.js > ${title}`).disabled === true, disabled, `${runner}: ${name}`);
      assert.strictEqual((results.get(caseNo(number)) || {}).outcome, resultLine ? outcome : undefined, `${runner}: ${name}`);
    }
  }
}));

test('a run that failed or was stopped never ends as one in which everything passed', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6846', () => {
  const root = newProject('failed-runs');
  const file = writeFile(root, 'a.test.js', `veridgerKind('UNIT');\ntest('a', veridgerCase('${caseNo(1)}', () => {}));\n`
    + `describe('S', () => { test('b', veridgerCase('${caseNo(2)}', () => {})); });\n`);
  const outcomes = ({ results }) => [1, 2].map((number) => {
    const { outcome, message } = results.get(caseNo(number));
    return message === undefined || message === null ? outcome : `${outcome}: ${message}`;
  });
  const everyTest = (message) => [`ERROR: ${message}`, `ERROR: ${message}`];
  const passed = ['PASS', 'PASS'];

  // the results of the whole run as Jest gives them; `success` is still false when the reporters run
  const jest = (more, status = 'passed') => outcomes(runJest(root, [[file, [jestResult(['a'], 'passed'), jestResult(['S', 'b'], status)]]], {},
    { success: false, wasInterrupted: false, numFailedTests: 0, numFailedTestSuites: 0, numRuntimeErrorTestSuites: 0, snapshot: {}, ...more }));
  assert.deepStrictEqual(jest({}), passed);
  assert.deepStrictEqual(jest({ wasInterrupted: true }), everyTest('the run was interrupted'));
  assert.deepStrictEqual(jest({ runExecError: { message: 'no worker' } }), everyTest('no worker'));
  for (const more of [{ numRuntimeErrorTestSuites: 1 }, { numFailedTestSuites: 1 }, { numFailedTests: 1 }, { snapshot: { failure: true } }]) {
    assert.deepStrictEqual(jest(more), everyTest('the run failed, and no test says why'), JSON.stringify(more));
  }
  assert.deepStrictEqual(jest({ numFailedTests: 1 }, 'failed'), ['PASS', 'FAIL'], 'a failed test says why');

  // a run that is not complete, or that failed by itself, is explained by no test without a number, and by no test that skipped
  const jestBeside = (more, beside, status = 'passed') => outcomes(runJest(root, [[file, [jestResult(['a'], 'passed'), jestResult(['S', 'b'], status),
    jestResult(['no number'], beside)]]], {}, { numFailedTests: 1, ...more }));
  assert.deepStrictEqual(jestBeside({}, 'failed'), passed, 'the failed test without a number is all that is wrong');
  assert.deepStrictEqual(jestBeside({ snapshot: { failure: true, unmatched: 1, unchecked: 0, filesRemoved: 0 } }, 'failed'), passed);
  for (const [more, message] of [[{ wasInterrupted: true }, 'the run was interrupted'], [{ runExecError: { message: 'no worker' } }, 'no worker'],
    ...[{ unmatched: 0 }, { unmatched: 1, unchecked: 2 }, { unmatched: 1, filesRemoved: 1 }].map((snapshot) =>
      [{ snapshot: { failure: true, ...snapshot } }, 'the run failed, and no test says why'])]) {
    for (const status of ['passed', 'pending']) {
      assert.deepStrictEqual(jestBeside(more, 'failed', status), everyTest(message), `${message} ${status}`);
    }
  }
  assert.deepStrictEqual(jestBeside({ wasInterrupted: true }, 'passed', 'failed'), ['ERROR: the run was interrupted', 'FAIL']);
  assert.deepStrictEqual(jestBeside({ runExecError: { message: 'no worker' } }, 'passed', 'failed'), ['PASS', 'FAIL']);
  assert.deepStrictEqual(jestBeside({ numFailedTests: 0 }, 'passed', 'pending'), ['PASS', 'SKIP: skipped (pending)']);

  // with `bail` Jest leaves the files behind the failed one, and says so in its counts alone
  const files = { numTotalTestSuites: 3, numPassedTestSuites: 1, numFailedTestSuites: 1, numPendingTestSuites: 0 };
  assert.deepStrictEqual(jestBeside(files, 'failed'), everyTest('the run stopped before all test files had run'));
  assert.deepStrictEqual(jestBeside({ ...files, numPendingTestSuites: 1 }, 'failed'), passed);

  const silent = 'failed without an error (a hook, the setup or the module itself)';
  const children = [{ test: 'a', state: 'passed' }, { suite: 'S', children: [{ test: 'b', state: 'passed' }] }];
  const vitest = (reason) => outcomes(runVitest(root, [vitestModule({ moduleId: file, children })], [], reason));
  assert.deepStrictEqual(vitest('passed'), passed);
  assert.deepStrictEqual(vitest('interrupted'), everyTest('the run was interrupted'));
  assert.deepStrictEqual(vitest('failed'), everyTest(silent));
  const beside = [...children, { test: 'no number', state: 'failed', errors: [{ message: 'no' }] }];
  const vitestBeside = (unhandled, reason, more) => outcomes(runVitest(root, [vitestModule({ moduleId: file, children: beside, ...more })],
    unhandled, reason));
  assert.deepStrictEqual(vitestBeside([], 'failed'), passed, 'the failed test without a number is all that is wrong');
  assert.deepStrictEqual(vitestBeside([], 'interrupted'), everyTest('the run was interrupted'));
  assert.deepStrictEqual(vitestBeside(new Error('one alone'), 'passed'), everyTest('one alone'));
  const skipping = [{ test: 'a', state: 'skipped' }, { suite: 'S', children: [{ test: 'b', state: 'skipped' }] }];
  assert.deepStrictEqual(vitestBeside([], 'passed', { children: skipping, errors: [{ message: 'afterAll boom' }] }), everyTest('afterAll boom'));

  // node:test: the suite ends in its before() hook, with no test started and no word that it is a suite
  const hookFailed = { details: { error: { failureType: 'hookFailed', message: 'before boom' } } };
  const node = runNodeEvents(root, [nodeEvent('start', file, 0, 'a'), nodeEvent('pass', file, 0, 'a'),
    nodeEvent('start', file, 0, 'S'), nodeEvent('fail', file, 0, 'S', hookFailed)]);
  assert.deepStrictEqual(outcomes(node), ['PASS', 'ERROR: before boom']);
  assert.deepStrictEqual(Array.from(node.tests.keys()), ['a.test.js > a', 'a.test.js > S > b']);
  // the same of a suite without a test that the source shows, also when a test without a number fails too
  const passing = [nodeEvent('start', file, 0, 'a'), nodeEvent('pass', file, 0, 'a'), nodeEvent('start', file, 0, 'S'),
    nodeEvent('start', file, 1, 'b'), nodeEvent('pass', file, 1, 'b'), nodeEvent('pass', file, 0, 'S')];
  const unnumbered = [nodeEvent('start', file, 0, 'no number'),
    nodeEvent('fail', file, 0, 'no number', { details: { type: 'test', error: { failureType: 'hookFailed', message: 'its hook' } } })];
  assert.deepStrictEqual(outcomes(runNodeEvents(root, [...passing, ...unnumbered])), passed);
  for (const type of [undefined, 'suite']) {
    const empty = runNodeEvents(root, [...passing, ...unnumbered, nodeEvent('start', file, 0, 'Empty'),
      nodeEvent('fail', file, 0, 'Empty', { details: { ...hookFailed.details, type } })]);
    assert.deepStrictEqual(outcomes(empty), everyTest('before boom'));
    assert.ok(!empty.tests.has('a.test.js > Empty'));
  }
  // a file with no test in it that cannot run fails the run and no test of its own
  const broken = writeFile(root, 'broken.test.js', "veridgerKind('UNIT');\n");
  const alone = runNodeEvents(root, [nodeEvent('start', file, 0, 'a'), nodeEvent('pass', file, 0, 'a'),
    nodeEvent('start', broken, 0, broken), nodeEvent('fail', broken, 0, broken, hookFailed)]);
  assert.strictEqual(alone.results.get(caseNo(1)).outcome, 'ERROR');
}));

test('a Vitest test that the run left without a result is an ERROR and never a skipped one', veridgerCase('PG_LEDGER_MCP-TC-UNIT-7983', () => {
  const root = newProject('vitest-unfinished');
  const file = writeFile(root, 'a.test.js', ["veridgerKind('UNIT');", ...[1, 2].map((number) =>
    `test('t${number}', veridgerCase('${caseNo(number)}', () => {}));`)]);
  const behind = writeFile(root, 'b.test.js', `veridgerKind('UNIT');\ntest('t3', veridgerCase('${caseNo(3)}', () => {}));\n`);
  const outcomes = ({ results }) => Array.from(results.values(),
    ({ outcome, message }) => (message === undefined ? outcome : `${outcome}: ${message}`));
  const left = 'ERROR: the test did not finish';
  const vitest = (states, more, reason, others = []) => outcomes(runVitest(root, [vitestModule({ moduleId: file, ...more,
    children: states.map((state, index) => ({ test: `t${index + 1}`, state,
      errors: state === 'failed' ? [{ message: 'boom' }] : undefined })) }), ...others], [], reason));
  assert.deepStrictEqual(vitest(['passed', 'pending'], { errors: [{ message: 'afterAll boom' }] }, 'failed'),
    ['ERROR: afterAll boom', left]);
  assert.deepStrictEqual(vitest(['failed', 'pending'], { state: 'failed' }, 'failed'), ['FAIL: boom', left]);
  assert.deepStrictEqual(vitest(['passed', 'pending'], {}, 'passed'), ['PASS', left]);
  assert.deepStrictEqual(vitest(['passed', 'skipped'], {}, 'passed'), ['PASS', 'SKIP']);
  assert.deepStrictEqual(vitest(['passed', 'pending'], { state: 'pending' }, 'passed'), ['ERROR: the test file did not finish', left]);
  // `bail`: the test behind the failed one and the file behind it never ran
  const uncollected = vitestModule({ moduleId: behind, state: 'pending', children: [] });
  const bailed = ['FAIL: boom', left, 'ERROR: the test file did not finish'];
  assert.deepStrictEqual(vitest(['failed', 'pending'], { state: 'failed' }, 'interrupted', [uncollected]), bailed);

  // the same for a word of Jest that names no result
  const jest = (status) => outcomes(runJest(root, [[file, [jestResult(['t1'], 'passed'), jestResult(['t2'], status)]]]));
  assert.deepStrictEqual(jest('pending'), ['PASS', 'SKIP: skipped (pending)']);
  assert.deepStrictEqual([jest('running'), jest(undefined)], [['PASS', left], ['PASS', left]]);
}));

test('a node:test run that was stopped leaves no pass, and a process that ended early fails the tests of its file alone', veridgerCase('PG_LEDGER_MCP-TC-UNIT-7984', () => {
  const root = newProject('node-stopped');
  const [first, second] = ['a', 'b'].map((name, index) => writeFile(root, `${name}.test.js`, ["veridgerKind('UNIT');",
    ...[1, 2].map((number) => `test('t${number}', veridgerCase('${caseNo(index * 2 + number)}', () => {}));`),
    "test('no number', () => {});"]));
  const passing = (file, name, nesting = 0) => [nodeEvent('start', file, nesting, name), nodeEvent('pass', file, nesting, name)];
  const failing = (file, name, failureType, message) => [nodeEvent('start', file, 0, name),
    nodeEvent('fail', file, 0, name, { details: { error: { failureType, message } } })];
  const outcomes = (...events) => Array.from(runNodeEvents(root, events.flat()).results, ([caseId, { outcome, message }]) =>
    `${Number(caseId.slice(-4))} ${outcome}${message === null ? '' : `: ${message}`}`);
  const interrupted = 'ERROR: the run was interrupted';
  const left = 'ERROR: the test did not finish';
  assert.deepStrictEqual(outcomes(passing(first, 't1'), passing(second, 't1')), ['1 PASS', '3 PASS']);

  // the stream ends while a test is open, also one without a number or below another test
  assert.deepStrictEqual(outcomes(passing(first, 't1'), nodeEvent('start', first, 0, 't2')), [`1 ${left}`, `2 ${left}`]);
  assert.deepStrictEqual(outcomes(passing(first, 't1'), nodeEvent('start', second, 0, 'no number'), nodeEvent('start', second, 1, 'step')),
    [`1 ${interrupted}`, `3 ${left}`, `4 ${left}`]);
  assert.deepStrictEqual(outcomes(passing(first, 't1'), { type: 'test:interrupted', data: { tests: [] } }), [`1 ${interrupted}`]);
  // the signal of the run stops the process of a file: the file itself is aborted, though only a test without a number ran in it
  for (const type of ['testAborted', 'cancelledByParent']) {
    assert.deepStrictEqual(outcomes(passing(first, 't1'), passing(second, 'no number'), failing(second, second, type, 'stopped')),
      [`1 ${interrupted}`, '3 ERROR: stopped', '4 ERROR: stopped'], type);
  }

  // the process of one file ends before its tests do: the tests of the other file have their results
  assert.deepStrictEqual(outcomes(passing(first, 't1'), passing(second, 't1'), failing(second, 't2', 'cancelledByParent', 'still pending')),
    ['1 PASS', '3 ERROR: still pending', '4 ERROR: still pending']);
  assert.deepStrictEqual(outcomes(passing(first, 't1'), nodeEvent('start', second, 0, 't1'),
    failing(second, second, 'testCodeFailure', 'test failed')),
    ['1 PASS', `3 ${left}`, '4 ERROR: test failed']);
  // a test that its own signal stops is no end of the run
  assert.deepStrictEqual(outcomes(passing(first, 't1'), failing(first, 't2', 'testAborted', 'too late')), ['1 PASS', '2 ERROR: too late']);

  // the end of the run tells of an error that belongs to no test; a coverage below its threshold is none
  const summary = { type: 'test:summary', data: { success: false, counts: {} } };
  const coverage = (percent) => ({ type: 'test:coverage', data: { summary: {
    totals: { coveredLinePercent: percent, coveredBranchPercent: 90, coveredFunctionPercent: 90 },
    thresholds: { line: 80, branch: 80, function: 80 } } } });
  assert.deepStrictEqual(outcomes(passing(first, 't1'), summary), ['1 ERROR: the run failed outside its tests']);
  assert.deepStrictEqual(outcomes(passing(first, 't1'), coverage(90), summary), ['1 ERROR: the run failed outside its tests']);
  assert.deepStrictEqual(outcomes(passing(first, 't1'), coverage(70), summary), ['1 PASS']);
  assert.deepStrictEqual(outcomes(passing(first, 't1'), failing(first, 'no number', 'testCodeFailure', 'no'), summary), ['1 PASS']);

  // a helper of another file declares tests below the tests of this one; each keeps its own titles
  const helper = writeFile(root, 'helper.js', '');
  const nested = runNodeEvents(root, [nodeEvent('start', first, 0, 't1'), ...passing(helper, 'one', 1), ...passing(helper, 'two', 1),
    nodeEvent('pass', first, 0, 't1')]);
  assert.deepStrictEqual(Array.from(nested.tests.keys()), ['helper.js > one', 'helper.js > two', 'a.test.js > t1']);
  assert.strictEqual(nested.results.get(caseNo(1)).outcome, 'PASS');
}));

test('a real run of node:test that its signal stops ends without a pass, whatever file it stops in', veridgerCase('PG_LEDGER_MCP-TC-UNIT-7985', () => {
  const root = newProject('real-node-abort');
  const sdkPath = path.resolve(__dirname, 'veridger-sdk.js').replace(/\\/g, '/');
  const head = ["const test = require('node:test');", `const { veridgerCase, veridgerKind } = require('${sdkPath}');`,
    "veridgerKind('UNIT');"];
  const done = writeFile(root, 'a.test.js', [...head, `test('done', veridgerCase('${caseNo(1)}', () => {}));`]);
  // the signal comes when the test before the waiting one is over, and nothing but the signal ends the wait
  const waiting = writeFile(root, 'b.test.js', [...head, "test('ready', () => {});",
    "test('waits', () => new Promise((resolve) => { setTimeout(resolve, 600000); }));"]);
  const behind = writeFile(root, 'c.test.js', [...head, `test('behind', veridgerCase('${caseNo(2)}', () => {}));`]);
  const driver = writeFile(root, 'run.js', ["const { run } = require('node:test');",
    `const reporter = require(${JSON.stringify(path.join(__dirname, 'veridger-node-reporter.js'))});`,
    'const stop = new AbortController();',
    'const events = run({ files: process.argv.slice(2), concurrency: 1, signal: stop.signal });',
    "events.on('test:pass', ({ name }) => { if (name === 'ready') { stop.abort(); } });",
    'events.compose(reporter).resume();']);
  const resultsOut = path.join(root, 'out', 'r.ndjson');
  const { stderr } = childProcess.spawnSync(process.execPath, [driver, done, waiting, behind], {
    cwd: root, encoding: 'utf8',
    env: { ...process.env, NODE_TEST_CONTEXT: undefined, VERIDGER_PROJECT_ROOT: root, VERIDGER_RESULTS_OUT: resultsOut }
  });
  assert.ok(fs.existsSync(resultsOut), stderr);
  assert.deepStrictEqual(readNdjson(resultsOut).slice(1).map((row) => [row.case_id, row.outcome]),
    [[caseNo(1), 'ERROR'], [caseNo(2), 'ERROR']]);
}));

test('an error after the end of its test fails a file that node runs directly, and no test of it passes', veridgerCase('PG_LEDGER_MCP-TC-UNIT-7986', () => {
  const root = newProject('real-node-late-error');
  const sdkPath = path.resolve(__dirname, 'veridger-sdk.js').replace(/\\/g, '/');
  const file = writeFile(root, 'a.test.js', ["const test = require('node:test');",
    `const { veridgerCase, veridgerKind } = require('${sdkPath}');`, "veridgerKind('UNIT');", 'let ended;',
    'const late = new Promise((resolve) => { ended = resolve; });',
    `test('starts it', veridgerCase('${caseNo(1)}', () => { setImmediate(() => { ended(); throw new Error('late'); }); }));`,
    `test('waits for it', veridgerCase('${caseNo(2)}', () => late));`]);
  const reporterPath = path.join(__dirname, 'veridger-node-reporter.js');
  // some versions of Node.js send no summary of the run
  const withoutSummary = writeFile(root, 'without-summary.js', [`const reporter = require(${JSON.stringify(reporterPath)});`,
    "async function* others(source) { for await (const event of source) { if (event.type !== 'test:summary') { yield event; } } }",
    'module.exports = (source) => reporter(others(source));']);
  for (const [index, reporter] of [reporterPath, withoutSummary].entries()) {
    const resultsOut = path.join(root, 'out', `r${index}.ndjson`);
    const { status, stderr } = childProcess.spawnSync(process.execPath,
      [`--test-reporter=${url.pathToFileURL(reporter).href}`, '--test-reporter-destination=stdout', file], {
        cwd: root, encoding: 'utf8',
        env: { ...process.env, NODE_TEST_CONTEXT: undefined, VERIDGER_PROJECT_ROOT: root, VERIDGER_RESULTS_OUT: resultsOut }
      });
    assert.strictEqual(status, 1, stderr);
    assert.deepStrictEqual(readNdjson(resultsOut).slice(1).map((row) => [row.case_id, row.outcome]),
      [[caseNo(1), 'ERROR'], [caseNo(2), 'ERROR']], path.basename(reporter));
  }
}));

test('a Vitest failure counts whatever form its errors have, and a file or a suite that did not finish is no pass', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8124', () => {
  const root = newProject('vitest-forms');
  const file = writeFile(root, 'a.test.js', ["veridgerKind('UNIT');", `test('t1', veridgerCase('${caseNo(1)}', () => {}));`,
    `describe('S', () => { test('t2', veridgerCase('${caseNo(2)}', () => {})); });`]);
  const rows = ({ results }) => [1, 2].map((number) => {
    const { outcome, message } = results.get(caseNo(number));
    return message === undefined ? outcome : `${outcome}: ${message}`;
  });
  const errors = { message: 'one alone' };
  const both = Array(2).fill('ERROR: one alone');
  const unfinishedFile = Array(2).fill('ERROR: the test file did not finish');
  const unfinishedSuite = ['PASS', 'ERROR: the suite did not finish'];

  const vitest = ({ ofFile, ofSuite, ofTest }) => rows(runVitest(root, [vitestModule({ moduleId: file, ...ofFile, children: [
    { test: 't1', state: 'passed', ...ofTest }, { suite: 'S', ...ofSuite, children: [{ test: 't2', state: 'passed' }] }] })]));
  assert.deepStrictEqual(vitest({}), ['PASS', 'PASS']);
  assert.deepStrictEqual(vitest({ ofFile: { errors } }), both);
  assert.deepStrictEqual(vitest({ ofSuite: { errors } }), ['PASS', 'ERROR: one alone']);
  assert.deepStrictEqual(vitest({ ofFile: { state: 'failed' }, ofTest: { state: 'failed', errors } }), ['FAIL: one alone', 'PASS']);

  for (const state of ['pending', 'queued', 'running', 'run']) {
    assert.deepStrictEqual(vitest({ ofFile: { state } }), unfinishedFile, state);
    assert.deepStrictEqual(vitest({ ofSuite: { state } }), unfinishedSuite, state);
  }

  // a suite that is off turns the tests in it off, also those that the source does not show, and they are not unfinished
  for (const mode of ['skip', 'skipped', 'todo']) {
    const children = [{ test: 't1', state: 'passed' },
      { suite: 'made', mode, state: 'skipped', children: [{ test: 'x', state: 'pending' }] }];
    const { tests, results } = runVitest(root, [vitestModule({ moduleId: file, children })]);
    assert.strictEqual(tests.get('a.test.js > made > x').disabled, true, mode);
    assert.deepStrictEqual(Array.from(results.values()).map((row) => row.outcome), ['PASS'], mode);
  }
}));

test('a failure of a test that its source turns off has no result, explains no other failure and is not lost, in each reporter', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8125', () => {
  const root = newProject('off-but-failed');
  const file = writeFile(root, 'a.test.js', ["veridgerKind('UNIT');", `test.skip('off', veridgerCase('${caseNo(1)}', () => {}));`,
    `test('on', veridgerCase('${caseNo(2)}', () => {}));`]);
  const errors = [{ message: 'off boom' }];
  const jest = (more) => runJest(root, [[file,
    [jestResult(['off'], 'failed', { failureMessages: ['off boom'] }), jestResult(['on'], 'passed')], more]]);
  const vitest = (state) => runVitest(root, [vitestModule({ moduleId: file, state, children: [
    { test: 'off', mode: 'skip', state: 'failed', errors }, { test: 'on', state: 'passed' }] })]);
  const silent = 'failed without an error (a hook, the setup or the module itself)';
  for (const [runner, { tests, results }, message] of [
    ['jest', jest({}), 'off boom'], ['jest file', jest({ failureMessage: 'suite hook exploded' }), 'suite hook exploded'],
    ['vitest', vitest('passed'), 'off boom'], ['vitest file', vitest('failed'), silent],
    ['node', runNodeEvents(root, [nodeEvent('fail', file, 0, 'off', { details: { error: errors[0] } }),
      nodeEvent('pass', file, 0, 'on')]), 'off boom']
  ]) {
    assert.strictEqual(tests.get('a.test.js > off').disabled, true, runner);
    assert.deepStrictEqual(Array.from(results, ([caseId, row]) => [caseId, row.outcome, row.message]),
      [[caseNo(2), 'ERROR', message]], runner);
  }
}));

test('a failed node:test test without a number hides no other failure of the run or of the process of a file', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8126', () => {
  const root = newProject('node-causes');
  const [first, second] = ['a', 'b'].map((name, index) => writeFile(root, `${name}.test.js`, ["veridgerKind('UNIT');",
    ...[1, 2].map((number) => `test('t${number}', veridgerCase('${caseNo(index * 2 + number)}', () => {}));`),
    "test('no number', () => {});"]));
  const outcomesOf = (events, ending) => Array.from(runNodeEvents(root, events.flat(), ending).results, ([caseId, { outcome, message }]) =>
    `${Number(caseId.slice(-4))} ${outcome}${message === null ? '' : `: ${message}`}`).sort();
  const passing = (file) => [nodeEvent('start', file, 0, 't1'), nodeEvent('pass', file, 0, 't1')];
  const failing = (file) => [nodeEvent('start', file, 0, 'no number'), nodeEvent('fail', file, 0, 'no number',
    { details: { error: { failureType: 'testCodeFailure', message: 'no' } } })];
  const summary = (file = undefined, success = false) => ({ type: 'test:summary', data: { success, file } });
  const said = (message, more) => ({ type: 'test:diagnostic', data: { nesting: 0, message, ...more } });

  // the end of a process, as node:test tells it when a test in the file had a result
  const processOf = (file, error) => nodeEvent('complete', file, 0, file, { details: { error } });
  const testsFailed = { failureType: 'subtestsFailed', message: 'test failed', exitCode: 1, signal: null };
  const other = [passing(first), summary(first, true), processOf(first)];
  const failed = [failing(second), passing(second)];
  assert.deepStrictEqual(outcomesOf([...other, ...failed, summary(second), processOf(second, testsFailed), summary()]),
    ['1 PASS', '3 PASS']);
  const inSecond = (message) => ['1 PASS', `3 ERROR: ${message}`, `4 ERROR: ${message}`];
  const ended = 'the process of the test file ended before its tests did';
  assert.deepStrictEqual(outcomesOf([...other, ...failed, processOf(second, testsFailed), summary()]), inSecond(ended));
  assert.deepStrictEqual(outcomesOf([...other, passing(second), processOf(second), summary(undefined, true)]), inSecond(ended),
    'also when the process ended without a failure');
  for (const [error, message] of [[{ exitCode: 5, signal: null }, 'the process of the test file ended with the exit code 5'],
    [{ exitCode: null, signal: 'SIGKILL' }, 'the signal SIGKILL ended the process of the test file']]) {
    assert.deepStrictEqual(outcomesOf([...other, ...failed, summary(second), processOf(second, { ...testsFailed, ...error }), summary()]),
      inSecond(message));
  }
  // versions of Node.js without a summary do not tell of an early end, and a file without a test of node:test has none
  assert.deepStrictEqual(outcomesOf([passing(first), processOf(first), ...failed, processOf(second, testsFailed)]), ['1 PASS', '3 PASS']);
  assert.deepStrictEqual(outcomesOf([...other, processOf(second), nodeEvent('start', second, 0, second),
    nodeEvent('pass', second, 0, second), summary(undefined, true)]), ['1 PASS']);

  // what the run says of itself has no place in a file, or the first one
  const late = 'Error: Test "t1" generated asynchronous activity after the test ended';
  const top = { file: first, line: 1, column: 1 };
  const direct = [failing(first), passing(first)];
  assert.deepStrictEqual(outcomesOf([...direct, summary(first)]), ['1 PASS']);
  assert.deepStrictEqual(outcomesOf([...direct, said(late, top), summary(first)]), [`1 ERROR: ${late}`, `2 ERROR: ${late}`]);
  assert.deepStrictEqual(outcomesOf([...direct, passing(second), said(late), summary()]), [`1 ERROR: ${late}`, `3 ERROR: ${late}`]);
  assert.deepStrictEqual(outcomesOf([...direct, said('Error: of the test', { file: first, line: 4, column: 1 }), summary(first)]),
    ['1 PASS'], 'a test may say what it wants');
  // a coverage below its threshold explains a failed run, but no other failure
  const coverage = { type: 'test:coverage', data: { summary: { totals: { coveredLinePercent: 70 }, thresholds: { line: 80 } } } };
  const threshold = said('Error: 70.00% line coverage does not meet threshold of 80%.', { level: 'error' });
  assert.deepStrictEqual(outcomesOf([passing(first), threshold, coverage, summary()]), ['1 PASS']);
  assert.deepStrictEqual(outcomesOf([passing(first), said(late, top), threshold, coverage, summary()]),
    [`1 ERROR: ${late}`, `2 ERROR: ${late}`]);

  // events that stop before the end of the run, also behind the summary of one file
  for (const events of [[passing(first)], [...direct], [...other]]) {
    assert.deepStrictEqual(outcomesOf(events, []), ['1 ERROR: the run was interrupted']);
  }
  assert.deepStrictEqual(outcomesOf([...other, summary(undefined, true)], []), ['1 PASS']);
}));

test('in a real run of node:test a failed test without a number hides neither a late error nor another exit code', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8127', () => {
  const root = newProject('real-node-causes');
  const sdkPath = path.resolve(__dirname, 'veridger-sdk.js').replace(/\\/g, '/');
  const head = ["const test = require('node:test');", `const { veridgerCase, veridgerKind } = require('${sdkPath}');`,
    "veridgerKind('UNIT');"];
  const failing = "test('no number', () => { throw new Error('no'); });";
  const lateError = (first, statement) => [...head, failing, 'let ended;', 'const late = new Promise((resolve) => { ended = resolve; });',
    `test('starts it', veridgerCase('${caseNo(first)}', () => { setImmediate(() => { ended(); ${statement} }); }));`,
    `test('waits for it', veridgerCase('${caseNo(first + 1)}', () => late));`];
  const thrown = writeFile(root, 'a.test.js', lateError(1, "throw new Error('late');"));
  const rejected = writeFile(root, 'b.test.js', lateError(3, "Promise.reject(new Error('late'));"));
  const exits = writeFile(root, 'c.test.js', [...head, failing, `test('passes', veridgerCase('${caseNo(5)}', () => {}));`,
    "process.on('exit', () => { process.exitCode = 5; });"]);
  const calm = writeFile(root, 'd.test.js', [...head, failing, `test('passes', veridgerCase('${caseNo(6)}', () => {}));`]);
  const alone = writeFile(root, 'e.test.js', [...head, `test('passes', veridgerCase('${caseNo(7)}', () => { process.exitCode = 5; }));`]);
  const reporterUrl = url.pathToFileURL(path.join(__dirname, 'veridger-node-reporter.js')).href;
  const run = (name, ...args) => {
    const resultsOut = path.join(root, 'out', `${name}.ndjson`);
    const { status, stderr } = childProcess.spawnSync(process.execPath,
      [`--test-reporter=${reporterUrl}`, '--test-reporter-destination=stdout', ...args], {
        cwd: root, encoding: 'utf8',
        env: { ...process.env, NODE_TEST_CONTEXT: undefined, VERIDGER_PROJECT_ROOT: root, VERIDGER_RESULTS_OUT: resultsOut }
      });
    assert.ok(fs.existsSync(resultsOut), stderr);
    return [status, ...readNdjson(resultsOut).slice(1).map((row) => `${Number(row.case_id.slice(-4))} ${row.outcome}`).sort()];
  };
  assert.deepStrictEqual(run('all', '--test', thrown, rejected, exits, calm),
    [1, '1 ERROR', '2 ERROR', '3 ERROR', '4 ERROR', '5 ERROR', '6 PASS']);
  assert.deepStrictEqual(run('direct', thrown), [1, '1 ERROR', '2 ERROR']);
  assert.deepStrictEqual(run('calm', calm), [1, '6 PASS']);
  assert.deepStrictEqual(run('alone', alone), [5, '7 ERROR'], 'every test passed, and the process still failed');
}));

test('the fields that earlier versions read from the meta of a Vitest test are refused, and other fields belong to the project', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6847', () => {
  const root = newProject('vitest-meta');
  const moduleId = writeFile(root, 'm.spec.js', "veridgerKind('UNIT');\ntest('t', () => {});\n");
  const run = (meta) => runVitest(root, [vitestModule({ moduleId, children: [{ test: 't', state: 'passed', meta }] })]);
  for (const [field, meta] of [['veridger', { veridger: { kind: 'SEC' } }], ['testRef', { testRef: 'cart.adds' }]]) {
    const { tests, said, exitCode } = run(meta);
    assert.deepStrictEqual([tests, exitCode], [null, 1], field);
    assert.ok(said.includes(`m.spec.js > t: the meta field '${field}'`) && said.includes("veridgerCase('SHOP-TC-UNIT-0001'"), said);
  }
  assert.strictEqual(run({ title: { of: 'the project' }, tags: 'x', kind: 'any' }).tests.size, 1);
  // a run that asks for the results alone is refused the same
  const resultsOut = path.join(root, 'out', 'results-alone.ndjson');
  const alone = observed(() => {
    const reporter = new VeridgerVitestReporter({ resultsOut });
    reporter.onInit({ config: { root } });
    const meta = { veridger: { kind: 'SEC' } };
    reporter.onTestRunEnd([vitestModule({ moduleId, children: [{ test: 't', state: 'passed', meta }] })], [], 'passed');
  });
  assert.deepStrictEqual([fs.existsSync(resultsOut), alone.exitCode], [false, 1]);
  assert.ok(alone.said.includes("m.spec.js > t: the meta field 'veridger'"), alone.said);
}));

test('the Vitest reporter reads the TestModule, TestSuite and TestCase objects as static discovery names them', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6848', () => {
  const root = newProject('vitest-api');
  const specFile = writeFile(root, 'src/cart.spec.js', [
    "veridgerKind('UNIT');",
    "describe('Cart', () => {",
    `  test('adds', veridgerCase('${caseNo(1)}', () => {}));`,
    "  describe('Totals', () => {",
    `    test('sums > 0', veridgerCase('${caseNo(2)}', () => {}));`,
    `    test.skip('rounds', veridgerCase('${caseNo(3)}', () => {}));`,
    `    test('crashes', veridgerCase('${caseNo(4)}', () => {}));`,
    '  });',
    '});',
    `test('top level', veridgerCase('${caseNo(5)}', () => {}));`
  ]);
  const statics = discover.discoverFiles([specFile], { projectRoot: root, framework: 'vitest' });
  const children = [
    { suite: 'Cart', children: [
      { test: 'adds', state: 'passed' },
      { suite: 'Totals', children: [
        { test: 'sums > 0', state: 'passed', retryCount: 1, errors: [{ name: 'AssertionError', message: 'once' }] },
        { test: 'rounds', state: 'skipped', mode: 'skip' },
        { test: 'crashes', state: 'failed', errors: [{ name: 'TypeError', message: 'total is undefined' }] }
      ] }
    ] },
    { test: 'top level', state: 'failed', errors: [{ name: 'AssertionError', message: 'expected 1 to be 2' }] }
  ];
  for (const [given, mod] of [
    ['moduleId alone', vitestModule({ moduleId: specFile, children })],
    ['with relativeModuleId', vitestModule({ moduleId: specFile, relativeModuleId: 'src/cart.spec.js', children })]
  ]) {
    const { tests, results } = runVitest(root, [mod]);
    assert.deepStrictEqual(Array.from(tests.values()).map((row) => [row.name, row.case_ids, row.disabled === true]),
      statics.map(({ name, caseIds, disabled }) => [name, caseIds, disabled]), given);
    assert.ok(tests.has('src/cart.spec.js > Cart > Totals > sums > 0'), given);
    assert.deepStrictEqual(results.get(caseNo(2)), {
      format_version: 3, kind: 'result', case_id: caseNo(2), outcome: 'PASS', flaky: true, attempts: 2, duration_ms: 1, message: 'once'
    }, given);
    assert.deepStrictEqual(Array.from(results.values()).map((r) => r.outcome), ['PASS', 'PASS', 'ERROR', 'FAIL'], given);
    assert.strictEqual(results.has(caseNo(3)), false, given);
    assert.strictEqual(results.get(caseNo(5)).message, 'expected 1 to be 2', given);
  }
}));

test('the rows of .each tests and suites are the parts of the test that static discovery lists, and the worst one counts', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6849', () => {
  const root = newProject('vitest-describe-each');
  const specFile = writeFile(root, 'src/regions.spec.js', [
    "veridgerKind('INT');",
    "describe('Outer', () => {",
    "  describe.each(['eu', 'us'])('Region %s > edge', () => {",
    "    it.each([1, 2])('ships > %i', veridgerCase('SHOP-TC-INT-0001', () => {}));",
    "    describe('Nested > sub', () => {",
    "      it('routes > ok', veridgerCase('SHOP-TC-INT-0002', () => {}));",
    '    });',
    '  });',
    '});'
  ]);
  const statics = discover.discoverFiles([specFile], { projectRoot: root, framework: 'vitest' }).map((found) => found.name);
  assert.deepStrictEqual(statics, ['src/regions.spec.js > Outer > Region %s > edge > ships > %i',
    'src/regions.spec.js > Outer > Region %s > edge > Nested > sub > routes > ok']);
  const { tests, results } = runVitest(root, [vitestModule({ moduleId: specFile, children: [
    { suite: 'Outer', children: [
      { suite: 'Region eu > edge', each: true, children: [
        { test: 'ships > 1', each: true, state: 'passed', retryCount: 1, errors: [{ name: 'AssertionError', message: 'transient' }] },
        { test: 'ships > 2', each: true, state: 'failed', errors: [{ name: 'AssertionError', message: 'eu row 2 failed' }] },
        { suite: 'Nested > sub', children: [
          { test: 'routes > ok', state: 'passed', retryCount: 1, errors: [{ name: 'AssertionError', message: 'flaky route' }] }] }
      ] },
      { suite: 'Region us > edge', each: true, children: [
        { test: 'ships > 1', each: true, state: 'failed', errors: [{ name: 'TypeError', message: 'us row 1 crashed' }] },
        { test: 'ships > 2', each: true, state: 'skipped', note: 'skipped row' },
        { suite: 'Nested > sub', children: [{ test: 'routes > ok', state: 'passed' }] }
      ] }
    ] }
  ] })]);
  assert.deepStrictEqual(Array.from(tests.keys()), statics);
  assert.deepStrictEqual(results.get('SHOP-TC-INT-0001'), {
    format_version: 3, kind: 'result', case_id: 'SHOP-TC-INT-0001', outcome: 'ERROR', attempts: 5, duration_ms: 3,
    message: 'us row 1 crashed', part_count: 4,
    parts: [
      { name: 'Outer > Region us > edge > ships > 1', outcome: 'ERROR', duration_ms: 1, message: 'us row 1 crashed' },
      { name: 'Outer > Region eu > edge > ships > 2', outcome: 'FAIL', duration_ms: 1, message: 'eu row 2 failed' },
      { name: 'Outer > Region eu > edge > ships > 1', outcome: 'PASS', flaky: true, duration_ms: 1, message: 'transient' },
      { name: 'Outer > Region us > edge > ships > 2', outcome: 'SKIP', message: 'skipped row' }
    ]
  });
  assert.deepStrictEqual(results.get('SHOP-TC-INT-0002'), {
    format_version: 3, kind: 'result', case_id: 'SHOP-TC-INT-0002', outcome: 'PASS', flaky: true, attempts: 3, duration_ms: 2,
    message: 'flaky route', part_count: 2,
    parts: [
      { name: 'Outer > Region eu > edge > Nested > sub > routes > ok', outcome: 'PASS', flaky: true, duration_ms: 1, message: 'flaky route' },
      { name: 'Outer > Region us > edge > Nested > sub > routes > ok', outcome: 'PASS', duration_ms: 1 }
    ]
  });
}));

test('a row is given to the .each title that surely made its name, and to none when nothing tells', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6850', () => {
  const root = newProject('each-names');
  const load = (lines) => discover.loadFileTests(writeFile(root, 'src/each.test.js', lines), { projectRoot: root, framework: 'jest' });
  const source = load([
    "describe('Suite', () => {",
    `  it.each([['a']])('handles %s', veridgerCase('${caseNo(1)}', () => {}));`,
    "  it('handles critical failure', () => {});",
    "  test.each([{ label: 'x' }])('$label', () => {});",
    "  test.each([[1, 2]])('adds $a + $b', () => {});",
    '});'
  ]);
  const nameOf = (...titles) => (source.find(titles) || { name: null }).name;
  assert.strictEqual(nameOf('Suite', 'handles a row'), 'src/each.test.js > Suite > handles %s');
  assert.strictEqual(nameOf('Suite', 'handles critical failure'), 'src/each.test.js > Suite > handles critical failure');
  assert.strictEqual(nameOf('Suite', 'adds 1 + 2'), 'src/each.test.js > Suite > adds $a + $b');
  assert.strictEqual(nameOf('Suite', 'anything at all'), null, 'a template of placeholders alone names nothing');
  assert.strictEqual(nameOf('Other', 'handles a row'), null);
  assert.strictEqual(nameOf('handles a row'), null);
  assert.throws(() => testsOfSource('each-bare', `it.each([1])('%s', veridgerCase('${caseNo(1)}', () => {}));\n`), /needs a text beside the placeholders/);

  // a placeholder that a percent sign escapes is fixed text; the template with more of it is meant
  const escaped = load(["it.each([[1]])('%%s%s', () => {});", "it.each([[1]])('%s%s', () => {});", "it.each([[1]])('%%%s', () => {});",
    "it.each([[1]])('100%% of %s', () => {});"]);
  assert.strictEqual(escaped.find(['%s1']).titles[0], '%%s%s');
  assert.strictEqual(escaped.find(['11']), null);
  assert.strictEqual(escaped.find(['100% of rows']).titles[0], '100%% of %s');
  assert.strictEqual(escaped.find(['100 of rows']), null);
  // two titles that fit equally well name nothing
  assert.strictEqual(load(["it.each([1])('x %s', () => {});", "it.each([1])('%s y', () => {});"]).find(['x y']), null);

  // a title that matches nothing is given up, even against many placeholders; trying every split would never end
  const title = `${Array(60).fill('%s').join('-')} end`;
  const many = load([`it.each([[1]])('${title}', () => {});`]);
  assert.strictEqual(many.find(['-'.repeat(400)]), null);
  assert.strictEqual(many.find([`${Array(60).fill('v').join('-')} end`]).titles[0], title);
  assert.strictEqual(many.find([`${Array(59).fill('v').join('-')} end`]), null, 'one separator short');
}));

test('a .each title names its rows through the element of an array row and the index of the row too', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8403', () => {
  const root = newProject('each-positions');
  const source = discover.loadFileTests(writeFile(root, 'src/each.test.js', [
    "test.each([[1, 2]])('adds $0 and $1', () => {});",
    "test.for([['a', { name: 'n' }]])('row $# is $1.name', () => {});"
  ]), { projectRoot: root, framework: 'vitest' });
  const nameOf = (title) => (source.find([title]) || { name: null }).name;
  assert.strictEqual(nameOf('adds 1 and 2'), 'src/each.test.js > adds $0 and $1');
  assert.strictEqual(nameOf('row 0 is n'), 'src/each.test.js > row $# is $1.name');
  assert.strictEqual(nameOf('adds 1 or 2'), null);
  assert.strictEqual(nameOf('row 0 was n'), null);
}));

test('the %$ and %O placeholders stand for any text, and a path ends where its framework ends it', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8443', () => {
  const root = newProject('each-grammar');
  const load = (framework, name, rows, titles) => discover.loadFileTests(writeFile(root, `src/${name}.test.js`,
    titles.map((title) => `test.each(${rows})('${title}', () => {});`)), { projectRoot: root, framework });
  const titleOf = (source, title) => (source.find([title]) || { titles: [null] }).titles[0];
  // the names are the ones that jest-each 29.7 and 30.5 make: array rows go through the printf placeholders (table/array
  // formatTitle), object rows replace `$key` with every '.', letter and digit after it (table/interpolation: `\$(keys)[.\w]*`)
  const printf = load('jest', 'jest-arrays', '[[1]]', ['case %$ done', 'shows %O here']);
  assert.strictEqual(titleOf(printf, 'case 1 done'), 'case %$ done');
  assert.strictEqual(titleOf(printf, 'case %$ done'), 'case %$ done', 'Jest 29 leaves %$ as written');
  assert.strictEqual(titleOf(printf, 'shows 1 here'), 'shows %O here');
  const jest = load('jest', 'jest-objects', "[{ name: 'bob', 0: 7, a: { b: 7 } }]",
    ['hi $name. bye', 'costs $0.5 each', 'sum $0. end', 'at $a.b.']);
  assert.strictEqual(titleOf(jest, 'hi bob bye'), 'hi $name. bye', 'the dot after the key goes with it');
  assert.strictEqual(titleOf(jest, 'hi bob'), null);
  assert.strictEqual(titleOf(jest, 'costs 7 each'), 'costs $0.5 each');
  assert.strictEqual(titleOf(jest, 'sum 7 end'), 'sum $0. end');
  assert.strictEqual(titleOf(jest, 'at 7'), 'at $a.b.');
  const vitest = load('vitest', 'vitest', '[[1]]', ['case %$ done', 'hi $name. bye', 'costs $0.5 each']);
  assert.strictEqual(titleOf(vitest, 'case 1 done'), 'case %$ done');
  assert.strictEqual(titleOf(vitest, 'hi undefined bye'), 'hi $name. bye');
  assert.strictEqual(titleOf(vitest, 'costs 7 each'), null);
}));

test('a Jest .each title is filled by the rule of its table: printf for array rows, $names for object and template rows', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8621', () => {
  const root = newProject('each-table-kinds');
  const source = discover.loadFileTests(writeFile(root, 'src/each.test.js', [
    "test.each`",
    "  n    | user name",
    "  ${1} | ${'bob'}",
    "`('100%% of %s is $n', () => {});",
    "it.only.each`\n  이름\n  ${'bob'}\n`('안녕 $이름. 끝', () => {});",
    "test.each([['tea']])('%s costs $price', () => {});",
    "test.each([['tea']])('%d%% full', () => {});",
    "test.each([{ 이름: 'bob' }])('잘 가 $이름. 끝', () => {});",
    "describe.each([[1]])('group %s', () => {",
    "  test('keeps 100%% and $x as written', () => {});",
    "});"
  ]), { projectRoot: root, framework: 'jest' });
  const titlesAt = (...titles) => (source.find(titles) || { titles: null }).titles;
  // a tagged-template table fills only its own headings and `$#`: '%' stays, `%%` too
  assert.deepStrictEqual(titlesAt('100%% of %s is 1'), ['100%% of %s is $n']);
  assert.strictEqual(titlesAt('100% of rows is 1'), null);
  assert.deepStrictEqual(titlesAt('안녕 bob 끝'), ['안녕 $이름. 끝']);
  // a printf title leaves `$price` as written and turns %% into %
  assert.deepStrictEqual(titlesAt('tea costs $price'), ['%s costs $price']);
  assert.strictEqual(titlesAt('tea costs 5'), null);
  assert.deepStrictEqual(titlesAt('5% full'), ['%d%% full']);
  assert.deepStrictEqual(titlesAt('잘 가 bob 끝'), ['잘 가 $이름. 끝']);
  // a test without rows of its own under rows keeps its title
  assert.deepStrictEqual(titlesAt('group 1', 'keeps 100%% and $x as written'), ['group %s', 'keeps 100%% and $x as written']);
}));

test('a number with an exponent or a leading point is read as one value, so a test whose skip option is such a number is skipped as node:test skips it', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8417', () => {
  const root = newProject('option-numbers');
  const source = discover.loadFileTests(writeFile(root, 'src/options.test.js', [
    "const test = require('node:test');",
    "test('exponent', { skip: 1e-5 }, () => {});",
    "test('leading point', { skip: .5 }, () => {});",
    "test('plain', () => {});"
  ]), { projectRoot: root, framework: 'node-test' });
  assert.deepStrictEqual(source.tests.map((entry) => [entry.name, entry.disabled]), [
    ['src/options.test.js > exponent', true], ['src/options.test.js > leading point', true], ['src/options.test.js > plain', false]
  ]);
}));

test('a Vitest file that failed outside its tests gives the failure the time that the file ran', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8404', () => {
  const root = newProject('vitest-file-time');
  const moduleId = writeFile(root, 'src/t.spec.js', ["veridgerKind('UNIT');", `test('t', veridgerCase('${caseNo(1)}', () => {}));`]);
  const { results } = runVitest(root, [vitestModule({ moduleId, errors: [{ message: 'module boom' }], children: [], duration: 42.4 })]);
  assert.deepStrictEqual([results.get(caseNo(1)).outcome, results.get(caseNo(1)).duration_ms], ['ERROR', 42]);
}));

test('an odd or long title names its test the same in discovery and in a run, and equal titles in two files stay two', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6851', () => {
  const root = newProject('odd-names');
  const long = `${'\u00e9'.repeat(300)} end`;
  const file = writeFile(root, 'src/odd.test.js', `veridgerKind('UNIT');\ntest('${long}', veridgerCase('${caseNo(1)}', () => {}));\n`
    + `test('${long}!', () => {});\ntest(' tab\\there ', () => {});\ntest('plain', () => {});\n`);
  const other = writeFile(root, 'src/other.test.js', "veridgerKind('UNIT');\ntest('plain', () => {});\n");
  const statics = discover.discoverFiles([file, other], { projectRoot: root, framework: 'jest' }).map((found) => found.name);
  const { tests, results } = runJest(root, [
    [file, [long, `${long}!`, ' tab\there ', 'plain'].map((title) => jestResult([title], 'passed'))],
    [other, [jestResult(['plain'], 'passed')]]
  ]);
  assert.deepStrictEqual(Array.from(tests.keys()), statics);
  assert.strictEqual(statics.length, 5);
  assert.match(statics[0], /~[0-9a-f]{16}$/);
  assert.ok(Buffer.byteLength(statics[0], 'utf8') <= manifest.MAX_NAME_BYTES);
  assert.deepStrictEqual(statics.slice(2), ['src/odd.test.js > tab here', 'src/odd.test.js > plain', 'src/other.test.js > plain']);
  assert.strictEqual(results.get(caseNo(1)).outcome, 'PASS');
}));

test('an error whose members cannot be read costs no reporter the results of the run', veridgerCase('PG_LEDGER_MCP-TC-UNIT-8147', () => {
  const root = newProject('unreadable-errors');
  const file = writeFile(root, 'a.test.js', [
    "veridgerKind('UNIT');",
    `test('fails', veridgerCase('${caseNo(1)}', () => {}));`,
    `test('passes', veridgerCase('${caseNo(2)}', () => {}));`
  ]);
  const failing = () => { throw new Error('boom'); };
  const names = ['name', 'code', 'cause', 'message', 'stack', 'matcherResult', 'error', 'failureType'];
  const getters = Object.defineProperties({}, Object.fromEntries(names.map((name) => [name, { get: failing }])));
  const proxy = new Proxy({}, { get: failing, ownKeys: failing, getPrototypeOf: failing });
  for (const unreadable of [getters, proxy]) {
    const runs = {
      jest: runJest(root, [[file, [
        jestResult(['fails'], 'failed', { failureDetails: [unreadable, { error: unreadable }], failureMessages: [unreadable] }),
        jestResult(['passes'], 'passed')
      ]]]),
      // a diagnostic of a test and the meta of a Vitest test are values that the test gave too
      node: runNodeEvents(root, [
        nodeEvent('start', file, 0, 'fails'), nodeEvent('fail', file, 0, 'fails', { details: { error: unreadable } }),
        { type: 'test:diagnostic', data: { nesting: 0, file, message: unreadable } },
        nodeEvent('start', file, 0, 'passes'), nodeEvent('pass', file, 0, 'passes')
      ]),
      vitest: runVitest(root, [vitestModule({ moduleId: file, children: [
        { test: 'fails', state: 'failed', errors: [unreadable], meta: unreadable },
        { test: 'passes', state: 'passed', meta: unreadable }] })])
    };
    for (const [runner, { results }] of Object.entries(runs)) {
      assert.strictEqual(results.get(caseNo(1)).outcome, 'FAIL', runner);
      assert.strictEqual(results.get(caseNo(2)).outcome, 'PASS', runner);
    }
    const outside = runJest(root, [[file, [], { testExecError: unreadable, failureMessage: 'the file did not load' }]]);
    assert.strictEqual(outside.results.get(caseNo(1)).message, 'the file did not load');
  }
}));

test('a Jest file that only its failureMessage calls failed is an ERROR, and no message is ever "[object Object]"', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6852', () => {
  const root = newProject('jest-file-failure');
  const file = writeFile(root, 'a.test.js', `veridgerKind('UNIT');\ntest('t', veridgerCase('${caseNo(1)}', () => {}));\n`);
  const row = (testResults, more) => {
    const { outcome, message } = runJest(root, [[file, testResults, more]]).results.get(caseNo(1));
    return [outcome, message];
  };
  const failed = (message) => jestResult(['t'], 'failed', { failureMessages: [message] });
  assert.deepStrictEqual(row([jestResult(['t'], 'passed')], { failureMessage: 'open handle' }), ['ERROR', 'open handle']);
  assert.deepStrictEqual(row([failed('no')], { failureMessage: 't: no' }), ['FAIL', 'no']);
  assert.deepStrictEqual(row([failed({ message: 'from an object' })]), ['FAIL', 'from an object']);
  assert.deepStrictEqual(row([], { testExecError: {}, failureMessage: 'suite failed to run' }), ['ERROR', 'suite failed to run']);
  assert.deepStrictEqual(row([], { testExecError: {} }), ['ERROR', 'the test file failed without an error message']);
  assert.deepStrictEqual(row([], { testExecError: { code: 'ERR_X' } }), ['ERROR', 'ERR_X']);
  assert.deepStrictEqual(row([], { testExecError: 'plain text' }), ['ERROR', 'plain text']);
}));

test('the type declarations name every export of the SDK', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6853', () => {
  const declarations = fs.readFileSync(path.join(__dirname, 'veridger-sdk.d.ts'), 'utf8');
  const declared = Array.from(declarations.matchAll(/^export declare (?:const|function) (\w+)/gm), (m) => m[1]).sort();
  const sdk = require('./veridger-sdk.js');
  assert.deepStrictEqual(declared, Object.keys(sdk).sort());
  const parametersOf = (declaration) => Array.from(declaration.slice(declaration.lastIndexOf('(')).matchAll(/(\w+):/g), (m) => m[1]);
  const functions = Array.from(declarations.matchAll(/^export declare function (\w+).*$/gm), (m) => [m[1], parametersOf(m[0])]);
  assert.deepStrictEqual(functions, [veridgerKind, veridgerCase].map((given) =>
    [given.name, /\(([^)]*)\)/.exec(given.toString())[1].split(', ')]));
  assert.strictEqual(typeof SDK_VERSION, /const SDK_VERSION: (\w+);/.exec(declarations)[1]);
  assert.ok(Object.isFrozen(sdk), 'what one file takes from the SDK, no other can change');
}));

test('static discovery reads regular expressions, template escapes, type arguments and expression suites as JavaScript does', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6854', () => {
  // a regular expression with a quote inside a template interpolation ends where JavaScript ends it
  assert.deepStrictEqual(titlesOfSource('interp', "const s = `${/'/.test(x)}`; it('after template', () => {});"), ['after template']);
  // a static template name is its cooked value, as the running test gets it
  assert.deepStrictEqual(titlesOfSource('escape', 'it(`case \\u0041`, () => {});\nit(`tab\\x41 \\u{42}`, () => {});'), ['case A', 'tabA B']);
  // TypeScript type arguments between .each and its rows
  assert.deepStrictEqual(titlesOfSource('generic', 'it.each<[number, (n: number) => void]>([[1, () => {}]])(\'row %i\', (n) => {});\n'
    + "test<string>('direct', () => {});"), ['row %i', 'direct']);
  // the tests of an expression-bodied suite carry the name of the suite
  assert.deepStrictEqual(titlesOfSource('arrow', "describe('Outer', () => it('inner', () => {}));\nit('after', () => {});"), ['Outer > inner', 'after']);
  assert.deepStrictEqual(titlesOfSource('generic-object', "it.each<{ a: number; b: () => void }>([])('row %i', () => {});\n"
    + "it.each<{ a: number }>`a`('row $a', () => {});\ntest.failing('fails', () => {});"), ['row %i', 'row $a', 'fails']);
  // the type that a callback gives back is no body of it, whatever arrows and braces it has
  const child = "t.test('s', () => {})";
  for (const callback of [`(t): (() => void) => { ${child}; return () => {}; }`, `(t): () => void => { ${child}; return () => {}; }`,
    `function (t): { a: number } { ${child}; return { a: 1 }; }`, `function (t): void { ${child}; }`, `function (this: Suite, t: Context) { ${child}; }`,
    `async (t): Promise<{ a: number }> => { await ${child}; }`, `function (t): A | { a: 1 } | (new () => B)[] { ${child}; }`,
    `(t): t is Array<{ a: 1 }> => ${child}`, `function <T extends { a: 1 }>(t: T): asserts t is T { ${child}; }`,
    `(t): T extends { a: 1 } ? { b: 2 } : () => void => { ${child}; }`]) {
    assert.deepStrictEqual(titlesOfSource('return-types', `test('t', ${callback});\ntest('after', () => {});`), ['t > s', 'after'], callback);
  }
  assert.throws(() => testsOfSource('return-types', `test('t', veridgerCase('${caseNo(1)}', (t): (() => void) => { t.test('s', veridgerCase('${caseNo(2)}',`
    + ' () => {})); return () => {}; }));'), /t: a test with a number has a subtest with a number/);
  assert.deepStrictEqual(testsOfSource('return-types', "describe('S', { skip: true }, function (): { a: number } { it('c', () => {}); return { a: 1 }; });",
    'node-test').map(({ title, disabled }) => [title, disabled]), [['S > c', true]]);
  // a '/' after a postfix operator divides; the test on the same line is kept
  assert.deepStrictEqual(titlesOfSource('postfix', "let x = 1; const y = x++ / 2; it('after division', () => {});\n"
    + "let z = 4; const w = z-- / 2 / 1; it('after decrement', () => {});"), ['after division', 'after decrement']);
  // a '/' after a block or the condition of an if starts a regular expression, whose text is no test
  assert.deepStrictEqual(titlesOfSource('block', [
    'function f() {}',
    "/it('ghost', () => {})/.test(s);",
    "if (ok) /test('ghost two', () => {})/.test(s);",
    "const o = { a: 1 } / 2; it('real', () => {});"
  ].join('\n')), ['real']);
}));

test('an object literal is the options of a test only when it is the whole argument', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6855', () => {
  const disabled = (source) => testsOfSource('literal-bounds', source, 'node-test').map((found) => found.disabled);
  for (const options of ['{ skip: true }', '{ skip: true } as any', '({ skip: true }) as Options', '{ skip: true } as unknown as Options<Mode>[]',
    '({ skip: true } satisfies Options)', '{ skip: true } as const']) {
    assert.deepStrictEqual(disabled(`test('skipped', ${options}, () => {});\n`), [true], options);
    assert.deepStrictEqual(disabled(`describe('S', ${options}, () => { it('child', () => {}); });\n`), [true], options);
  }
  assert.deepStrictEqual(disabled("test('fixture', ({ skip }) => {});\n"), [false], 'the parameter of a callback is no option');
  for (const options of ['{ skip: true }.never ? 1 : undefined', '{ skip: true } || fallback', '{ skip: true } as any != other',
    '{ skip: true } as any < other', '{ skip: true } as any()', '{ skip: true } as any.prop']) {
    for (const source of [`test('t', ${options}, () => {});`, `describe('S', ${options}, () => { it('t', () => {}); });`]) {
      assert.throws(() => disabled(source), /src\/probe\.test\.ts:2: an object literal in the place of the options/, source);
    }
  }
}));

test('--files0-from reads NUL-ended paths exactly as written, a blank --tool gives the default name, and an option that is unknown or given twice is refused', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6856', () => {
  const root = newProject('files0');
  const srcDir = newProject('files0/src');
  const written = [];
  const source = (index) => `veridgerKind('UNIT');\nit('case ${index}', () => {});\n`;
  [' lead space.test.js', 'plain.test.js'].forEach((name, index) => {
    writeFile(srcDir, name, source(index));
    written.push(name);
  });
  // Capability probe: include newline filenames only on file systems that allow them.
  ['line\nbreak.test.js', 'carriage\rreturn.test.js'].forEach((name) => {
    try {
      writeFile(srcDir, name, source(written.length));
      written.push(name);
    } catch (err) {
      if (err.code !== 'EINVAL' && err.code !== 'ENOENT' && err.code !== 'EPERM') {
        throw err;
      }
    }
  });
  const list = writeFile(root, 'files0.txt', `${written.map((name) => `${path.join(srcDir, name)}\0`).join('')}\0`);
  const out = path.join(root, 'out', 'files0.ndjson');
  const scan = (...args) => discover.runCli([`--out=${out}`, `--root=${root}`, ...args], 'jest');
  assert.strictEqual(scan(`--files0-from=${list}`), written.length);
  assert.deepStrictEqual(readNdjson(out).slice(1).map((row) => row.name.split(' > ').pop()).sort(),
    written.map((name, index) => `case ${index}`).sort());

  fs.writeFileSync(list, Buffer.from([0x61, 0xff, 0x00]));
  assert.throws(() => scan(`--files0-from=${list}`), /invalid --files0-from path/);

  // blank or control-only --tool= falls back to the default tool name
  for (const rawTool of ['', '   ', '\u0000\u200B']) {
    assert.strictEqual(scan(`--tool=${rawTool}`, path.join(srcDir, 'plain.test.js')), 1);
    assert.strictEqual(readNdjson(out)[0].tool, 'veridger-jest-discover');
  }
  assert.throws(() => scan('--unknown=1', srcDir), /unknown option/);
  assert.throws(() => scan(`--root=${root}`, srcDir), /an option given twice/);
  // after `--` everything is a file
  assert.strictEqual(scan('--', path.join(srcDir, 'plain.test.js')), 1);
  assert.throws(() => scan('--', '--unknown=1'), (err) => err.code === 'ENOENT');
}));

test('a slash is a division or a regular expression by the grammar around it, never by the one token before it', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6857', () => {
  // each probe holds a quote in what must be a division, or a test in what must be a regular expression
  const divisions = [
    'const a = obj.return / 2, b = "/";', 'const a = obj.in / 2, b = "/";', 'const a = obj.for(1) / 2, b = "/";',
    'const a = obj?.typeof / 2, b = "/";', 'const a = this.#case / 2, b = "/";', 'const a = obj.if(1) / 2, b = "/";',
    'const a = { while(x) { return 1; }, return: 2 }.return / 2, b = "/";', 'const a = { v: 1 } / 2, b = "/";',
    'const a = function () {} / 2, b = "/";', 'const a = class { in() {} } / 2, b = "/";', 'const a = x++ / 2, b = "/";',
    'const a = x! / 2, b = "/";', 'const a = \uC774\uB984 / 2, b = "/";', 'const a = `${{ v: 1 } / 2}` + "/";',
    'const a = b ? { v: 1 } / 2 : 3, c = "/";', 'const a = async function () {} / 2, b = "/";',
    'const a = [1].length / 2, b = "/";', 'switch (1) { case { v: 1 } / 2: break; }; const b = "/";',
    'type = 4\n/ 2; const b = "/";', 'type\n/ 2; const b = "/";', 'import.meta.x\n/ 2; const b = "/";', 'type T = A; const a = b\n/ 2, c = "/";',
    'let a = b\n/ 2, c = "/";', 'var a, d = b\n/ 2, c = "/";', 'let a\nb\n/ 2; const c = "/";', 'const a = obj.break\n/ 2, c = "/";',
    'const a = b as number / 2, c = "/";', 'const a = (b as number\n/ 2), c = "/";', 'const a = (b) / 2, c = "/";', 'const of = 4, a = of / 2, b = "/";',
    'const a = obj.as\n/ 2; const s = "/";', 'const a = { as: 1 }; a.as\n/ 2; const s = "/";', 'const a = obj.satisfies\n/ 2; const s = "/";',
    'const a = b as number\n(x)\n/ 2; const s = "/";', 'const a = b as Box<number>\n[x]\n/ 2; const s = "/";'
  ];
  const literal = '/test("GHOST", () => {})/';
  const regexes = [
    `lbl: { run(); } ${literal}.test(x);`, `switch (y) { case x: { run(); } ${literal}.test(x); }`,
    `switch (y) { case a ? b : c: { run(); } ${literal}.test(x); }`, `switch (y) { default: { run(); } ${literal}.test(x); }`,
    `function f() {} ${literal}.test(x);`, `class C { return() {} } ${literal}.test(x);`, `if (y) ${literal}.test(x);`,
    `for (const r of ${literal}.source) {}`, `const f = () => { run(); }\n${literal}.test(x);`, `const a = [...${literal}.source];`,
    `export default function () {} ${literal}.test(x);`, `const a = b ? ${literal} : c;`, `try { run(); } finally { run(); } ${literal}.test(x);`,
    `const a = { r: ${literal} };`, `a\nlbl: { run(); } ${literal}.test(x);`, `do ${literal}.test(x); while (y) ${literal}.test(x);`,
    `type T = { a: number }\n${literal}.test(x);`, `type T = {\n  a: number\n}\n${literal}.test(x);`,
    `type U = { a: 1 } | { b: 2 }\n${literal}.test(x);`, `export type U =\n  | { a: 1 }\n  | { b: 2 }\n${literal}.test(x);`,
    `type N = A\n${literal}.test(x);`, `interface Box<T> { v: T }\n${literal}.test(x);`, `import { a } from "m"\n${literal}.test(x);`,
    `import "m"\n${literal}.test(x);`, `import type { A } from "m"\n${literal}.test(x);`, `import a\n  from "m"\n${literal}.test(x);`,
    `export { a } from "m"\n${literal}.test(x);`, `declare const q: { a: 1 }\n${literal}.test(x);`,
    `function g(): Promise<void> { run(); } ${literal}.test(x);`, `function h() { return\n{ run(); } ${literal}.test(x); }`,
    ...['break', 'continue', 'break lbl', 'continue lbl', 'debugger', 'break /* why */', 'if (x) break'].flatMap((jump) => [
      `lbl: for (;;) { ${jump}\n${literal}.test(x); }`, `lbl: for (;;) { ${jump}\n{ run(); } ${literal}.test(x); }`]),
    `function* g() { yield\n{ run(); } ${literal}.test(x); }`, `let a\n${literal}.test(x);`, `var a = 1, b\n${literal}.test(x);`,
    `let a: A | B\n${literal}.test(x);`, `let a: (x: A) => B\n${literal}.test(x);`,
    `function f(): void { run(); } ${literal}.test(x);`, `function f(): { a: 1 } { return { a: 1 }; } ${literal}.test(x);`,
    `class C { m(): { a: 1 } { return { a: 1 }; } n(): void {} } ${literal}.test(x);`, `declare function f(): void\nif (y) { run(); } ${literal}.test(x);`
  ];
  for (const line of [...divisions, ...regexes]) {
    assert.deepStrictEqual(titlesOfSource('slash', `${line}\ntest('real', () => {});\n`), ['real'], line);
  }
  // after the type of an assertion a new line reads both ways, so nothing is guessed
  for (const line of ['const a = { v: 1 } as const', 'const a = b satisfies B', 'const a = b as Record<string, number>', 'const a = b as Box<A> as Box<B>',
    'const a = b as (x: number) => string', 'const a = b as T extends U ? A : B', 'const a = b as { v: number }', 'const a = b as {\n  v: number;\n}',
    'const a = b as () => { v: number }', 'const a = b as Record<\n  string,\n  number\n>']) {
    assert.throws(() => titlesOfSource('slash', `${line}\n${literal}.test(x);\ntest('real', () => {});\n`),
      new RegExp(`probe\\.test\\.ts: line ${2 + line.split('\n').length}: a '/' after a type assertion`), line);
    assert.deepStrictEqual(titlesOfSource('slash', `${line};\n${literal}.test(x);\ntest('real', () => {});\n`), ['real'], line);
  }
  for (const line of ['const a = b as Record<string, number> / 2, c = "/";', 'const a = (b as Record<string, number>\n/ 2), c = "/";']) {
    assert.throws(() => titlesOfSource('slash', `${line}\ntest('real', () => {});\n`), /probe\.test\.ts: line \d: a '\/' after a type assertion/, line);
  }
  for (const line of ['const a = b as { v: number } / 2, c = "/";', 'const a = (b as Record<string, number>) / 2, c = "/";',
    `const a = b as T, f = () => ${literal};`, `const a = b as Record<string, number>;\n${literal}.test(x);`,
    `const a = b as Record<string, number>\nrun(); ${literal}.test(x);`]) {
    assert.deepStrictEqual(titlesOfSource('slash', `${line}\ntest('real', () => {});\n`), ['real'], line);
  }
  // the text between the tags of JSX is no code, whatever it looks like; type parameters are no JSX
  const [license, ...elements] = fs.readFileSync(path.join(__dirname, 'test_jsx_samples.txt'), 'utf8').trimEnd().split(/\r?\n\r?\n/);
  assert.match(license, /^SPDX-License-Identifier: /, 'the first block is the license and no sample');
  assert.strictEqual(elements.length, 9);
  for (const element of elements) {
    for (const fileName of ['probe.test.tsx', 'probe.test.jsx']) {
      assert.deepStrictEqual(titlesOfSource('jsx', `test('renders', () => { render(${element}); });\ntest('next', () => {});\n`,
        'jest', fileName), ['renders', 'next'], element);
    }
  }
  for (const [fileName, line] of [['probe.test.tsx', 'const f = <T,>(x: T) => "/";'], ['probe.test.tsx', 'const f = <T extends U>(x: T) => "/";'],
    ['probe.test.tsx', 'let f: <T>(x: T) => T;'], ['probe.test.ts', 'const a = <p>b;'], ['probe.test.js', 'const a = b < c, d = "/";']]) {
    assert.deepStrictEqual(titlesOfSource('no-jsx', `${line}\ntest('real', () => {});\n`, 'jest', fileName), ['real'], line);
  }
  // elements that never end are read a bounded number of times: with each one read to the end of the file this takes most of an hour
  const unclosed = (text) => titlesOfSource('unclosed', `test('real', () => {});\n${text}`, 'jest', 'probe.test.tsx');
  assert.deepStrictEqual(unclosed('a = <b>\n'.repeat(200000)), ['real']);
  assert.throws(() => unclosed('a = <b c={'.repeat(20)), /line 3: the '\{' is never closed/);
  // a type looks like an element that never ends: reading for its end costs the elements further down nothing, in a large file too
  const filler = `// ${'x'.repeat(96)}\n`.repeat(45000);
  assert.deepStrictEqual(unclosed(`let f: <T>(x: T) => T;\n${filler}test('renders', () => { render(<p>don't</p>); });\n`),
    ['real', 'renders']);
  // each of these is a tag that never ends: with one reading of the rest of the file for each, this takes most of an hour
  assert.deepStrictEqual(unclosed(`a = <b\n${': <b\n'.repeat(200000)}`), ['real']);
  assert.deepStrictEqual(titlesOfSource('code-points', [
    "test('\\u{0000041}', () => {});", "test('\\u{00000000000000000000042}', () => {});", "test(`\\u{1F600}`, () => {});"
  ].join('\n')), ['A', 'B', '\u{1F600}']);
}));

test('the options object marks a test as its runner does', veridgerCase('PG_LEDGER_MCP-TC-UNIT-6858', () => {
  const disabled = (options, framework) => testsOfSource('option-forms', `test('t', ${options}, () => {});\n`, framework)[0].disabled;
  for (const [options, nodeTest, others] of [
    ['{ skip: 1 }', true, true], ['({ skip: true })', true, true], ["{ 'todo': 'later' }", true, true], ['{ skip: !0 }', true, true],
    ['{ skip: 0 }', true, false], ['{ todo: null }', true, false], ['{ skip: false }', false, false], ['{ skip: undefined }', false, false],
    ["{ skip: '' }", false, false], ['{ skip: isCi() }', false, false], ['{ nested: { skip: true } }', false, false],
    ["{ ['skip']: true }", true, true], ["{ [('todo')]: 'later' }", true, true], ["{ ['other']: true }", false, false],
    ['{ skip: true, skip: false }', false, false], ["{ skip: false, 'skip': true }", true, true],
    ["{ skip: true, ['skip']: undefined }", false, false],
    ['{ skip: false, todo: true }', true, true], ['{ skip: true, skip: isCi() }', false, false], ['{ skip: -1 }', true, true],
    ['{ skip: +1 }', true, true],
    ['{ skip: -0 }', true, false], ['{ skip: +(0) }', true, false], ['{ skip: ~-1 }', true, false], ['{ skip: !-1 }', false, false],
    ["{ skip: +'' }", true, false], ['{ skip: - -1 }', true, true], ['{ skip: true as boolean }', true, true],
    ['{ skip: <boolean>false }', false, false],
    ['<Options>{ skip: true }', true, true], ['<{ skip: boolean }>({ skip: true })', true, true],
    ['<Options>{ skip: true, skip: false }', false, false],
    ['{ skip: 1 + 0 }', true, true], ['{ skip: 0n + 0n }', true, false], ["{ skip: 'waits for '\n + 'a fix' }", true, true], ["{ skip: '' + '' }", false, false],
    ['{ skip: () => false }', true, true], ['{ skip: [] }', true, true], ['{ skip: `see ${issue}` }', true, true],
    // what a run decides is no matter of the source
    ["{ skip: process.env.STAGE === 'live' }", false, false], ["{ skip: Symbol('x') }", false, false], ['{ skip: BigInt(0) }', false, false],
    ["{ skip: isCi() && 'not here' }", false, false], ['{ skip: `${issue}` }', false, false], ['{ skip: (isCi() || true) as boolean }', false, false]
  ]) {
    assert.strictEqual(disabled(options, 'node-test'), nodeTest, `node:test ${options}`);
    assert.strictEqual(disabled(options, 'vitest'), others, `vitest ${options}`);
  }
  for (const source of ["test('t', { [mark]: true }, () => {});", "test('t', { ['sk' + 'ip']: true }, () => {});",
    "describe('S', { [mark]: true }, () => { test('t', () => {}); });", "test('t', { [mark]: true } as any, () => {});",
    "test('t', ({ [mark]: true }) as any, () => {});"]) {
    assert.throws(() => testsOfSource('option-keys', source, 'node-test'), /src\/probe\.test\.ts:2: a computed key in the options/, source);
  }
  // what may hold a mark that the source does not show is refused, and any other name without a value is fine
  for (const options of ['{ ...base }', '{ timeout: 5, ...base }', '{ skip }', '{ todo }', '{ get skip() { return true; } }', '{ skip() {} }']) {
    assert.throws(() => disabled(options, 'node-test'), /src\/probe\.test\.ts:2: the options of a test must be written as names with values/, options);
  }
  assert.strictEqual(disabled('{ timeout, concurrency: 2 }', 'node-test'), false);
  // a value that every run works out alike is told when it is not worked out here
  for (const value of ['+[]', '-[]', '+{}', '-{}', '+/a/', 'false || true', '1n - 1n', '2 * 0', 'true ? 0 : 1', '[1].length', '`${1}`', '(false || true) as boolean',
    'false || true as boolean']) {
    for (const name of ['skip', 'todo']) {
      assert.throws(() => disabled(`{ ${name}: ${value} }`, 'node-test'),
        new RegExp(`src/probe\\.test\\.ts:2: the value of ${name} must be a literal`), value);
    }
  }
  // Vitest takes the options after the callback too; the others do not
  const late = (framework) => testsOfSource('late-options', "test('t', () => {}, { skip: true });\n", framework)[0].disabled;
  assert.deepStrictEqual(['vitest', 'node-test'].map(late), [true, false]);
  // what node:test itself says of the same options
  const root = newProject('node-marks');
  const given = ['{ skip: 1 }', '{ skip: 0 }', '{ todo: null }', '{ skip: false }', '{ skip: undefined }', "{ skip: '' }",
    "{ ['skip']: true }", '{ skip: true, skip: false }', '{ skip: false, skip: true }', "{ todo: true, ['todo']: undefined }",
    '{ skip: -1 }', '{ skip: +1 }',
    '{ skip: -0 }', '{ skip: ~-1 }', '{ skip: !-1 }', "{ skip: +'' }", "{ todo: '' }", '{ skip: 0n }', '{ skip: 1 + 0 }', '{ skip: 0n + 0n }',
    "{ skip: 'a ' + 'reason' }", "{ skip: '' + '' }", '{ skip: () => false }', '{ skip: [] }', '{ todo: {} }', '{ skip: /a/ }', '{ skip: NaN }'];
  const file = writeFile(root, 'marks.js', ["const test = require('node:test');", 'function veridgerKind() {}', "veridgerKind('UNIT');",
    ...given.map((o, i) => `test('t${i}', ${o}, () => {});`)]);
  const manifestOut = path.join(root, 'out', 'm.ndjson');
  const ran = rawNodeTests(root, [file], {
    args: [`--test-reporter=${url.pathToFileURL(path.join(__dirname, 'veridger-node-reporter.js')).href}`, '--test-reporter-destination=stdout'],
    env: { VERIDGER_PROJECT_ROOT: root, VERIDGER_MANIFEST_OUT: manifestOut }
  });
  const marked = ran.map(({ isMarked }) => isMarked);
  assert.deepStrictEqual(given.map((o) => disabled(o, 'node-test')), marked);
  // the reporter says the same of the run
  assert.deepStrictEqual(readNdjson(manifestOut).slice(1).map((row) => row.disabled === true), marked);
}));

test('a project of ES modules runs its tests with the copied folder', veridgerCase('PG_LEDGER_MCP-TC-UNIT-7847', () => {
  const root = newProject('es-modules');
  writeFile(root, 'package.json', '{"type":"module"}\n');
  // the files that the guide says to leave out: they test the adapters
  const leftOut = ['test_adapters.js', 'test_jsx_samples.txt', 'sdk-calls.js'];
  for (const name of namesIn(__dirname).filter((found) => !leftOut.includes(found))) {
    fs.cpSync(path.join(__dirname, name), path.join(root, 'adapters', 'js', name), { recursive: true });
  }
  writeFile(root, 'cart.test.js', ["import test from 'node:test';",
    "import { veridgerCase, veridgerKind } from './adapters/js/veridger-sdk.js';", "veridgerKind('UNIT');",
    `test('adds', veridgerCase('${caseNo(1)}', () => {}));`]);
  const resultsOut = path.join(root, 'out', 'r.ndjson');
  const run = childProcess.spawnSync(process.execPath,
    ['--test', '--test-reporter=./adapters/js/veridger-node-reporter.js', 'cart.test.js'], {
      cwd: root, encoding: 'utf8',
      env: { ...process.env, NODE_TEST_CONTEXT: undefined, VERIDGER_PROJECT_ROOT: root, VERIDGER_RESULTS_OUT: resultsOut }
    });
  assert.strictEqual(run.status, 0, run.stderr);
  assert.deepStrictEqual(readNdjson(resultsOut).slice(1).map((row) => [row.case_id, row.outcome]), [[caseNo(1), 'PASS']]);
  assert.deepStrictEqual(discover.discoverFiles([root], { projectRoot: root }).map((found) => found.name), ['cart.test.js > adds'],
    'a discovery from the root of the project lists its tests alone');
}));

test('a run is found by its titles, the first of two equal ones, before the rows of a title with placeholders', veridgerCase('PG_LEDGER_MCP-TC-UNIT-990471', () => {
  const file = path.join(tmpRoot, 'by-titles.test.js');
  fs.writeFileSync(file, [
    "veridgerKind('UNIT');",
    "describe('cart', () => {",
    "  it.each([1, 2])('adds %i items', () => {});",
    "  it('adds 2 items', () => {});",
    "  it('adds 2 items', () => {});",
    '});'
  ].join('\n'));
  const source = discover.loadFileTests(file, { projectRoot: tmpRoot });
  const [rows, written, again] = source.tests;
  assert.strictEqual(source.find(['cart', 'adds 2 items']), written);
  assert.notStrictEqual(source.find(['cart', 'adds 2 items']), again);
  assert.strictEqual(source.find(['cart', 'adds 1 items']), rows);
  assert.strictEqual(source.find(['cart', 'removes it']), null);
  assert.strictEqual(source.find(['cart,adds 2 items']), null);
}));
