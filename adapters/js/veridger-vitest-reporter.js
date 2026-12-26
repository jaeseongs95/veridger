// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');
const {
  INTERRUPTED, NOT_FINISHED, RunFailure, RunRecorder, durationOf, reporterSettings, writeRun
} = require('./veridger-run-recorder.js');

const NO_ERROR_GIVEN = 'failed without an error (a hook, the setup or the module itself)';

const FILE_NOT_FINISHED = 'the test file did not finish';
/** The states of a test that was skipped, by its source, by a filter or by itself. */
const SKIPPED_STATES = new Set(['skipped', 'skip', 'todo']);
/** The states of a module that has not run to its end; a run that is over leaves them when it was stopped or a worker was lost. */
const UNFINISHED_STATES = new Set(['pending', 'queued']);

function isDisabledMode(mode) {
  return mode === 'skip' || mode === 'todo';
}

function classifyVitestError(errors) {
  if (!Array.isArray(errors) || errors.length === 0) {
    // a failure that carries no error is no failed assertion: something stopped the test, as an error does
    return { outcome: 'ERROR', message: null };
  }
  const first = errors[0];
  const msg = manifest.errorText(first);
  const name = first && typeof first.name === 'string' ? first.name : '';
  if (name === 'ReferenceError' || name === 'TypeError' || name === 'SyntaxError' || name === 'RangeError') {
    return { outcome: 'ERROR', message: msg };
  }
  if (/^(?:ReferenceError|TypeError|SyntaxError|RangeError):/.test(manifest.sanitizeMessage(msg) || '')) {
    return { outcome: 'ERROR', message: msg };
  }
  return { outcome: 'FAIL', message: msg };
}

/**
 * One run of a test as an attempt; Vitest has already folded its retries. A test that was not skipped and has no result (Vitest 3/4
 * calls it `pending`) was left by a run that stopped before or in it.
 */
function attemptOf({ state, disabled, errors, retryCount, isFlaky, duration, skipMessage }) {
  const retries = Number.isInteger(retryCount) && retryCount > 0 ? retryCount : 0;
  const durationMs = durationOf(duration);
  if (state === 'passed' || state === 'pass') {
    const flaky = isFlaky || retries > 0;
    return {
      outcome: 'PASS',
      flaky,
      attempts: flaky ? Math.max(2, retries + 1) : 1,
      durationMs,
      message: flaky ? classifyVitestError(errors).message : null
    };
  }
  if (state === 'failed' || state === 'fail') {
    return { ...classifyVitestError(errors), attempts: retries + 1, durationMs };
  }
  return disabled || SKIPPED_STATES.has(state) ? { outcome: 'SKIP', durationMs, message: skipMessage }
    : { outcome: 'ERROR', durationMs, message: NOT_FINISHED };
}

/**
 * The titles of a Vitest 3/4 TestCase or TestSuite: its name after the names of the suites of its `parent` chain, which
 * Vitest 3/4 always gives. `fullName` is never split, since a title may hold the ` > ` that Vitest joins it with.
 */
function titlesOfV3(entity) {
  const titles = [String(entity.name)];
  let cur = entity.parent;
  let guard = 0;
  while (cur && typeof cur === 'object' && guard < 128) {
    guard++;
    if (cur.type === 'suite') {
      titles.unshift(String(cur.name));
    }
    cur = cur.parent;
  }
  return titles;
}

/** What is wrong with the meta of a test, or null: nothing reads the fields of earlier versions, so what they declare is lost. */
function problemOfMeta(meta) {
  const field = meta && typeof meta === 'object' ? ['veridger', 'testRef'].find((name) => meta[name] !== undefined) : undefined;
  return field === undefined ? null : `the meta field '${field}' of a test is no longer read: write the number of its test case in `
    + "the source, test('adds item', veridgerCase('SHOP-TC-UNIT-0001', () => { ... }))";
}

function v2ErrorsOf(task) {
  return task.result && Array.isArray(task.result.errors) ? task.result.errors : [];
}

/** True when something under this v2 task failed, which is reported there and explains the failed state of the task. */
function hasFailureBelow(task) {
  const children = task && Array.isArray(task.tasks) ? task.tasks : [];
  return children.some((child) => Boolean(child) && ((child.result && child.result.state === 'fail')
    || (child.type === 'suite' && (v2ErrorsOf(child).length > 0 || hasFailureBelow(child)))));
}

/** Every suite below a `TestCollection` of Vitest 3/4, at any depth. */
function* suitesBelow(collection) {
  if (collection && typeof collection.allSuites === 'function') {
    yield* collection.allSuites();
  } else if (collection && typeof collection.suites === 'function') {
    for (const suite of collection.suites()) {
      yield suite;
      yield* suitesBelow(suite.children);
    }
  }
}

function testsBelow(collection) {
  return collection && typeof collection.allTests === 'function' ? Array.from(collection.allTests()) : [];
}

function v3ErrorsOf(entity) {
  const errors = typeof entity.errors === 'function' ? entity.errors() : [];
  return Array.isArray(errors) ? errors : [];
}

function v3Failed(entity) {
  return v3ErrorsOf(entity).length > 0 || (typeof entity.state === 'function' && entity.state() === 'failed');
}

/** @returns {VitestTestResult} */
function v3ResultOf(testCase) {
  return (typeof testCase.result === 'function' ? testCase.result() : testCase.result) || {};
}

/**
 * Whether a module or a suite of Vitest 3/4 failed in a way that nothing below it reports: it has errors of its own (a hook,
 * the code outside the tests), or its state is failed while no test and no suite in it failed.
 */
function failedItself(entity) {
  if (v3ErrorsOf(entity).length > 0) {
    return true;
  }
  return v3Failed(entity)
    && !testsBelow(entity.children).some((testCase) => ['failed', 'fail'].includes(v3ResultOf(testCase).state))
    && !Array.from(suitesBelow(entity.children)).some(v3Failed);
}

/**
 * The part of a Vitest 3/4 `TestModule` that this reporter reads (`relativeModuleId` exists from Vitest 4 on).
 * @typedef {object} VitestTestModule
 * @property {string} [moduleId]
 * @property {string} [relativeModuleId]
 * @property {{ filepath?: string }} [task] the runner file task behind the module
 * @property {{ allTests?: () => Iterable<object> }} [children]
 * @property {() => unknown[]} [errors]
 * @property {() => string} [state] `passed`, `failed`, `skipped`, `pending` or `queued`
 */

/**
 * The part of a Vitest 3/4 `TestResult` that this reporter reads.
 * @typedef {object} VitestTestResult
 * @property {string} [state] `passed`, `failed`, `skipped` or `pending`
 * @property {unknown[]} [errors]
 * @property {string} [note] the reason given to a skipped test
 */

/** What the end of a run tells of a failure, or null; `errors` are the ones that belong to no test, a list or one alone. */
function runFailure(files, errors, reason) {
  const list = Array.isArray(errors) ? errors : [errors].filter(Boolean);
  if (list.length > 0) {
    // an error that no test made may have stopped any of them
    return { kind: RunFailure.STOPPED, message: classifyVitestError(list).message || NO_ERROR_GIVEN };
  }
  if (reason === 'interrupted') {
    return { kind: RunFailure.STOPPED, message: INTERRUPTED };
  }
  const hasFailed = (typeof reason === 'string' && reason !== 'passed')
    || files.some((file) => file && file.result && file.result.state === 'fail');
  return hasFailed ? { kind: RunFailure.OF_TESTS, message: NO_ERROR_GIVEN } : null;
}

/** Dormant unless a manifest or a results file is set, by an option or an environment variable. */
class VeridgerVitestReporter {
  constructor(options) {
    this._settings = reporterSettings(options, { tool: 'veridger-vitest-reporter', framework: 'vitest' });
    this._projectRoot = this._settings.projectRoot;
    this._recorder = null;
    this._vitest = null;
    this._flushed = !this._settings.manifestOut && !this._settings.resultsOut;
  }

  onInit(ctx) {
    this._vitest = ctx || null;
    this._flushed = !this._settings.manifestOut && !this._settings.resultsOut;
    if (!this._projectRoot && ctx && ctx.config && ctx.config.root) {
      this._projectRoot = ctx.config.root;
    }
  }

  /**
   * Vitest v1/v2 completion hook; `errors` are the errors that belong to no file (an unhandled rejection). It gets no reason, so
   * Vitest itself says whether the run was cancelled, by a person or by `bail`.
   */
  onFinished(files, errors) {
    this._recordRun(Array.isArray(files) ? files : [], (file) => this._collectV2File(file), errors,
      this._vitest !== null && this._vitest.isCancelling ? 'interrupted' : null);
  }

  /**
   * Vitest v3/v4 completion hook. `reason` comes from the modules alone, so a run with unhandled errors may end as `passed`
   * though Vitest itself exits with a failure.
   */
  onTestRunEnd(testModules, unhandledErrors, reason) {
    this._recordRun(Array.isArray(testModules) ? testModules : [], (mod) => this._collectTestModule(mod), unhandledErrors, reason);
  }

  _recordRun(files, collect, errors, reason) {
    if (this._flushed) {
      return;
    }
    this._recorder = new RunRecorder(this._projectRoot || process.cwd(), this._settings.framework);
    files.filter(Boolean).forEach(collect);
    this._recorder.endRun(runFailure(files, errors, reason));
    writeRun(this._recorder, this._settings);
    this._flushed = true;
  }

  _addFailure(file, titles, errors, duration) {
    this._recorder.addFailureAround(file, titles, {
      message: classifyVitestError(errors).message || NO_ERROR_GIVEN,
      durationMs: durationOf(duration)
    });
  }

  _addTest(file, titles, meta, disabled, attempt) {
    const entry = this._recorder.addTest(file, titles, disabled);
    const problem = problemOfMeta(meta);
    if (problem !== null) {
      this._recorder.addProblem(`${entry.name}: ${problem}`);
    }
    this._recorder.addRun(entry, titles, attempt);
  }

  _collectV2File(file) {
    const rawFile = file.filepath || file.name;
    for (const task of Array.isArray(file.tasks) ? file.tasks : []) {
      this._walkV2Task(task, [], rawFile, isDisabledMode(file.mode));
    }
    if (!isDisabledMode(file.mode) && (!file.result || file.result.state === 'run')) {
      this._recorder.addFailureAround(rawFile, [], { message: FILE_NOT_FINISHED });
    }
    this._addV2Failure(file, rawFile, []);
  }

  /** A failed file or suite whose tests all passed failed in a hook or outside any test, and says so even with no error. */
  _addV2Failure(task, rawFile, titles) {
    const errors = v2ErrorsOf(task);
    if (errors.length > 0 || (task.result && task.result.state === 'fail' && !hasFailureBelow(task))) {
      this._addFailure(rawFile, titles, errors, task.result.duration);
    }
  }

  _walkV2Task(task, ancestors, rawFile, inheritedDisabled) {
    if (!task) {
      return;
    }
    const disabled = inheritedDisabled || isDisabledMode(task.mode);
    const titles = [...ancestors, String(task.name)];
    if (task.type === 'suite') {
      for (const child of Array.isArray(task.tasks) ? task.tasks : []) {
        this._walkV2Task(child, titles, rawFile, disabled);
      }
      this._addV2Failure(task, rawFile, titles);
      return;
    }
    if (task.type !== 'test' && task.type !== 'custom') {
      // no test that this reporter knows: only its failure counts, for the tests beside it
      const errors = v2ErrorsOf(task);
      if (errors.length > 0 || (task.result && task.result.state === 'fail')) {
        this._addFailure(rawFile, ancestors, errors, task.result.duration);
      }
      return;
    }
    const result = task.result || {};
    this._addTest(rawFile, titles, task.meta, disabled, attemptOf({
      state: result.state,
      disabled,
      errors: result.errors,
      retryCount: result.retryCount,
      isFlaky: false,
      duration: result.duration,
      skipMessage: disabled ? `disabled (${task.mode || 'skip'})` : null
    }));
  }

  /** @param {VitestTestModule} mod */
  _collectTestModule(mod) {
    const rawFile = mod.moduleId || (mod.task && mod.task.filepath) || mod.relativeModuleId;
    for (const testCase of testsBelow(mod.children)) {
      const mode = (testCase.options && testCase.options.mode) || (testCase.task && testCase.task.mode);
      const disabled = isDisabledMode(mode);
      const result = v3ResultOf(testCase);
      const diagnostic = typeof testCase.diagnostic === 'function' ? (testCase.diagnostic() || {}) : {};
      const meta = typeof testCase.meta === 'function' ? testCase.meta() : testCase.meta;
      this._addTest(rawFile, titlesOfV3(testCase), meta, disabled, attemptOf({
        state: result.state,
        disabled,
        errors: result.errors,
        retryCount: diagnostic.retryCount,
        isFlaky: diagnostic.flaky === true,
        duration: diagnostic.duration,
        skipMessage: disabled ? `disabled (${mode})` : (result.note || null)
      }));
    }

    if (typeof mod.state === 'function' && UNFINISHED_STATES.has(mod.state())) {
      this._recorder.addFailureAround(rawFile, [], { message: FILE_NOT_FINISHED });
    }
    // a failure of the module or of a suite in a hook (`beforeAll`/`afterAll`) or outside any test is always recorded
    if (failedItself(mod)) {
      this._addFailure(rawFile, [], v3ErrorsOf(mod), null);
    }
    for (const suite of suitesBelow(mod.children)) {
      if (failedItself(suite)) {
        this._addFailure(rawFile, titlesOfV3(suite), v3ErrorsOf(suite), null);
      }
    }
  }
}

module.exports = VeridgerVitestReporter;
