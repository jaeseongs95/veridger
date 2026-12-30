// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');
const {
  INTERRUPTED, NOT_FINISHED, RunFailure, RunRecorder, durationOf, errorList, outcomeOfError, reporterSettings, writeRun
} = require('./veridger-run-recorder.js');

const { Outcome } = manifest;

const NO_ERROR_GIVEN = 'failed without an error (a hook, the setup or the module itself)';

/** The oldest major version of Vitest that the reporter supports: it and the next one call `onTestRunEnd`. */
const OLDEST_VITEST = 4;

const FILE_NOT_FINISHED = 'the test file did not finish';
const SUITE_NOT_FINISHED = 'the suite did not finish';
/** The states of a test that was skipped, by its source, by a filter or by itself, and the modes that skip one. */
const SKIPPED = new Set(['skipped', 'skip', 'todo']);
/** The states of a file or a suite that has not run to its end; a run that is over leaves them when it was stopped or lost a worker. */
const UNFINISHED_STATES = new Set(['pending', 'queued', 'running', 'run']);

/**
 * What the reporter reads of a file, a suite or a test of Vitest: `viewOf` makes one.
 * @typedef {object} VitestView
 * @property {string} type `suite` (also for a file) or `test`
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

/** A property of a Vitest object, which is a method on some and a plain value on others. */
function propertyOf(entity, name) {
  return typeof entity[name] === 'function' ? entity[name]() : entity[name];
}

/** @returns {VitestView} */
function viewOf(entity) {
  const { mode } = entity.options || {};
  if (entity.type === 'test') {
    const result = propertyOf(entity, 'result') || {};
    const diagnostic = propertyOf(entity, 'diagnostic') || {};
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
      meta: propertyOf(entity, 'meta')
    };
  }
  // a file (TestModule) tells how long it ran; a suite of a file does not
  const diagnostic = propertyOf(entity, 'diagnostic') || {};
  return {
    type: 'suite',
    name: String(entity.name),
    mode,
    state: propertyOf(entity, 'state'),
    errors: errorList(propertyOf(entity, 'errors')),
    children: Array.from(entity.children ? entity.children[Symbol.iterator]() : [], viewOf),
    duration: diagnostic.duration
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
 * One run of a test as an attempt; Vitest has already folded its retries. A test that was not skipped and has no result (Vitest
 * calls it `pending`) was left by a run that stopped before or in it.
 * @param {VitestView} test
 * @param {boolean} isOff
 */
function attemptOf({ mode, state, errors, retryCount, isFlaky, duration, note }, isOff) {
  const retries = Number.isInteger(retryCount) && retryCount > 0 ? retryCount : 0;
  const durationMs = durationOf(duration);
  if (state === 'passed') {
    const flaky = isFlaky || retries > 0;
    return {
      outcome: Outcome.PASS,
      flaky,
      attempts: flaky ? Math.max(2, retries + 1) : 1,
      durationMs,
      message: flaky ? classifyVitestError(errors).message : null
    };
  }
  if (state === 'failed') {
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
  const field = meta && typeof meta === 'object' ? ['veridger', 'testRef'].find((name) => manifest.memberOf(meta, name) !== undefined) : undefined;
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
    this._flushed = !this._settings.manifestOut && !this._settings.resultsOut;
  }

  /** A version that does not call `onTestRunEnd` would leave no file and say nothing, so it is refused here, where it shows. */
  onInit(ctx) {
    this._flushed = !this._settings.manifestOut && !this._settings.resultsOut;
    if (!this._flushed && ctx && Number.parseInt(ctx.version, 10) < OLDEST_VITEST) {
      throw new Error(`veridger-vitest-reporter: Vitest ${ctx.version} is not supported. The reporter supports Vitest 4 and 5.`);
    }
    if (!this._projectRoot && ctx && ctx.config && ctx.config.root) {
      this._projectRoot = ctx.config.root;
    }
  }

  /**
   * The completion hook of Vitest. `reason` comes from the modules alone, so a run with unhandled errors may end as `passed`
   * though Vitest itself exits with a failure.
   */
  onTestRunEnd(testModules, unhandledErrors, reason) {
    this._recordRun(testModules, (mod) => {
      const file = mod.moduleId || (mod.task && mod.task.filepath) || mod.relativeModuleId;
      this._recordSuite(viewOf(mod), file, [], false);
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
    if (suite.errors.length > 0 || (!hasFailed && suite.state === 'failed')) {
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
    return child.type === 'suite' ? this._recordSuite(child, file, titles, isInOff)
      : this._recordTest(child, file, titles, isInOff || SKIPPED.has(child.mode));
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
    return test.state === 'failed' && !hasNoResult;
  }
}

module.exports = VeridgerVitestReporter;
