// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');
const {
  INTERRUPTED, NOT_FINISHED, RunFailure, RunRecorder, durationOf, errorList, outcomeOfError, reporterSettings, writeRun
} = require('./veridger-run-recorder.js');

const { Outcome } = manifest;

const NO_ERROR_GIVEN = 'failed without an error (a hook, the setup or the module itself)';

const FILE_NOT_FINISHED = 'the test file did not finish';
const SUITE_NOT_FINISHED = 'the suite did not finish';
/** The states of a test that was skipped, by its source, by a filter or by itself, and the modes that skip one. */
const SKIPPED = new Set(['skipped', 'skip', 'todo']);
const PASSED_STATES = new Set(['passed', 'pass']);
const FAILED_STATES = new Set(['failed', 'fail']);
/** The states of a file or a suite that has not run to its end; a run that is over leaves them when it was stopped or lost a worker. */
const UNFINISHED_STATES = new Set(['pending', 'queued', 'running', 'run']);

/**
 * What the reporter reads of a file, a suite or a test, whatever version of Vitest gives it: `viewOfV2` and `viewOfV3` make one,
 * and the rest of this file knows no version.
 * @typedef {object} VitestView
 * @property {string} type `suite` (also for a file), `test`, or another type that this reporter does not know
 * @property {string} name
 * @property {string} [mode]
 * @property {string} [state]
 * @property {unknown[]} errors
 * @property {VitestView[]} children
 * @property {number} [duration]
 * @property {number} [retryCount]
 * @property {boolean} [isFlaky]
 * @property {string} [note] the reason given to a skipped test
 * @property {unknown} [meta]
 */

/** @returns {VitestView} */
function viewOfV2(task) {
  const result = task.result || {};
  return {
    type: task.type === 'custom' ? 'test' : task.type,
    name: String(task.name),
    mode: task.mode,
    state: result.state,
    errors: errorList(result.errors),
    children: errorList(task.tasks).filter(Boolean).map(viewOfV2),
    duration: result.duration,
    retryCount: result.retryCount,
    meta: task.meta
  };
}

/** A property of a Vitest 3/4 object, which is a method on some and a plain value on others. */
function valueOf(entity, name) {
  return typeof entity[name] === 'function' ? entity[name]() : entity[name];
}

/** @returns {VitestView} */
function viewOfV3(entity) {
  const { mode } = entity.options || {};
  if (entity.type === 'test') {
    const result = valueOf(entity, 'result') || {};
    const diagnostic = valueOf(entity, 'diagnostic') || {};
    return {
      type: 'test',
      name: String(entity.name),
      mode,
      state: result.state,
      errors: errorList(result.errors),
      children: [],
      duration: diagnostic.duration,
      retryCount: diagnostic.retryCount,
      isFlaky: diagnostic.flaky === true,
      note: result.note,
      meta: valueOf(entity, 'meta')
    };
  }
  return {
    type: 'suite',
    name: String(entity.name),
    mode,
    state: valueOf(entity, 'state'),
    errors: errorList(valueOf(entity, 'errors')),
    children: Array.from(entity.children ? entity.children[Symbol.iterator]() : [], viewOfV3)
  };
}

function classifyVitestError(errors) {
  if (errors.length === 0) {
    // a failure that carries no error is no failed assertion: something stopped the test, as an error does
    return { outcome: Outcome.ERROR, message: null };
  }
  const [first] = errors;
  const message = manifest.errorText(first);
  return { outcome: outcomeOfError(manifest.memberOf(first, 'name'), message), message };
}

/**
 * One run of a test as an attempt; Vitest has already folded its retries. A test that was not skipped and has no result (Vitest 3/4
 * calls it `pending`) was left by a run that stopped before or in it.
 * @param {VitestView} test
 * @param {boolean} isOff
 */
function attemptOf({ mode, state, errors, retryCount, isFlaky, duration, note }, isOff) {
  const retries = Number.isInteger(retryCount) && retryCount > 0 ? retryCount : 0;
  const durationMs = durationOf(duration);
  if (PASSED_STATES.has(state)) {
    const flaky = isFlaky || retries > 0;
    return {
      outcome: Outcome.PASS,
      flaky,
      attempts: flaky ? Math.max(2, retries + 1) : 1,
      durationMs,
      message: flaky ? classifyVitestError(errors).message : null
    };
  }
  if (FAILED_STATES.has(state)) {
    return { ...classifyVitestError(errors), attempts: retries + 1, durationMs };
  }
  if (isOff) {
    return { outcome: Outcome.SKIP, durationMs, message: `disabled (${SKIPPED.has(mode) ? mode : 'skip'})` };
  }
  return SKIPPED.has(state) ? { outcome: Outcome.SKIP, durationMs, message: note || null }
    : { outcome: Outcome.ERROR, durationMs, message: NOT_FINISHED };
}

/** What is wrong with the meta of a test, or null: nothing reads the fields of earlier versions, so what they declare is lost. */
function problemOfMeta(meta) {
  const field = meta && typeof meta === 'object' ? ['veridger', 'testRef'].find((name) => meta[name] !== undefined) : undefined;
  return field === undefined ? null : `the meta field '${field}' of a test is no longer read: write the number of its test case in `
    + "the source, test('adds item', veridgerCase('SHOP-TC-UNIT-0001', () => { ... }))";
}

/** What the end of a run tells of a failure, or null; `errors` are the ones that belong to no test, a list or one alone. */
function runFailure(errors, reason) {
  const list = errorList(errors);
  if (list.length > 0) {
    // an error that no test made may have stopped any of them
    return { kind: RunFailure.STOPPED, message: classifyVitestError(list).message || NO_ERROR_GIVEN };
  }
  if (reason === 'interrupted') {
    return { kind: RunFailure.STOPPED, message: INTERRUPTED };
  }
  // a file that failed is recorded with its tests
  return typeof reason === 'string' && reason !== 'passed' ? { kind: RunFailure.OF_TESTS, message: NO_ERROR_GIVEN } : null;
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
    this._recordRun(files, (file) => {
      const view = viewOfV2(file);
      // a file that never ran has no result at all
      this._recordSuite({ ...view, state: view.state || 'queued' }, file.filepath || file.name, [], false);
    }, errors, this._vitest !== null && this._vitest.isCancelling ? 'interrupted' : null);
  }

  /**
   * Vitest v3/v4 completion hook. `reason` comes from the modules alone, so a run with unhandled errors may end as `passed`
   * though Vitest itself exits with a failure.
   */
  onTestRunEnd(testModules, unhandledErrors, reason) {
    this._recordRun(testModules, (mod) => {
      const file = mod.moduleId || (mod.task && mod.task.filepath) || mod.relativeModuleId;
      this._recordSuite(viewOfV3(mod), file, [], false);
    }, unhandledErrors, reason);
  }

  _recordRun(files, record, errors, reason) {
    if (this._flushed) {
      return;
    }
    this._recorder = new RunRecorder(this._projectRoot || process.cwd(), this._settings.framework);
    (Array.isArray(files) ? files : []).filter(Boolean).forEach(record);
    this._recorder.endRun(runFailure(errors, reason));
    writeRun(this._recorder, this._settings);
    this._flushed = true;
  }

  _addFailure(file, titles, errors, duration) {
    this._recorder.addFailureAround(file, titles, {
      message: classifyVitestError(errors).message || NO_ERROR_GIVEN,
      durationMs: durationOf(duration)
    });
  }

  /**
   * Records what is in a file (no titles) or a suite, and then a failure of its own: it has errors (a hook, the code outside the
   * tests), it did not finish, or it is called failed and nothing in it says why. Answers whether something in it failed
   * and was recorded, which explains why the suite or the file around it is called failed.
   * @param {VitestView} suite
   * @param {string} file
   * @param {string[]} titles the titles of the suites from the file down to this one
   * @param {boolean} isInOff whether a suite around it is switched off
   */
  _recordSuite(suite, file, titles, isInOff) {
    const isOff = isInOff || SKIPPED.has(suite.mode);
    let hasFailed = false;
    for (const child of suite.children) {
      hasFailed = this._recordChild(child, file, titles, isOff) || hasFailed;
    }
    if (!isOff && UNFINISHED_STATES.has(suite.state)) {
      this._recorder.addFailureAround(file, titles, { message: titles.length === 0 ? FILE_NOT_FINISHED : SUITE_NOT_FINISHED });
    }
    if (suite.errors.length > 0 || (!hasFailed && FAILED_STATES.has(suite.state))) {
      this._addFailure(file, titles, suite.errors, suite.duration);
      hasFailed = true;
    }
    return hasFailed;
  }

  /**
   * @param {VitestView} child
   * @param {string} file
   * @param {string[]} ancestors the titles of the suites around it
   * @param {boolean} isInOff whether a suite around it is switched off
   */
  _recordChild(child, file, ancestors, isInOff) {
    const titles = [...ancestors, child.name];
    if (child.type === 'suite') {
      return this._recordSuite(child, file, titles, isInOff);
    }
    if (child.type === 'test') {
      return this._recordTest(child, file, titles, isInOff || SKIPPED.has(child.mode));
    }
    // no test that this reporter knows: only its failure counts, for the tests beside it
    const hasFailed = child.errors.length > 0 || FAILED_STATES.has(child.state);
    if (hasFailed) {
      this._addFailure(file, ancestors, child.errors, child.duration);
    }
    return hasFailed;
  }

  /**
   * @param {VitestView} test
   * @param {string} file
   * @param {string[]} titles the titles of the suites around it and its own
   * @param {boolean} isOff whether it or a suite around it is switched off
   */
  _recordTest(test, file, titles, isOff) {
    const { name, isOff: hasNoResult } = this._recorder.addTest(file, titles, isOff, attemptOf(test, isOff));
    const problem = problemOfMeta(test.meta);
    if (problem !== null) {
      this._recorder.addProblem(`${name}: ${problem}`);
    }
    return FAILED_STATES.has(test.state) && !hasNoResult;
  }
}

module.exports = VeridgerVitestReporter;
