// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');
const discover = require('./veridger-js-discover.js');

const { Outcome } = manifest;

/** The part of a test that a failure around it makes: a hook, or the file itself. */
const OUTSIDE_PART = '(outside the test)';

/** What a runner says of a run as a whole that did not pass (see RunRecorder.endRun). */
const RunFailure = Object.freeze({ STOPPED: 'stopped', OWN: 'own', OF_TESTS: 'ofTests' });

/** What the reporters say of a run that something stopped. */
const INTERRUPTED = 'the run was interrupted';
/** What the reporters say of a test that the run left before it had a result: it is an ERROR, and no test that was skipped. */
const NOT_FINISHED = 'the test did not finish';

/** The names of the errors that JavaScript itself throws: the code is broken, and no assertion says so. */
const RUNTIME_ERROR_NAMES = Object.freeze(['ReferenceError', 'TypeError', 'SyntaxError', 'RangeError']);
const RUNTIME_ERROR_RE = new RegExp(`^(?:${RUNTIME_ERROR_NAMES.join('|')}):`);

/** The outcome of a test that failed with an error of this name and message: ERROR for one that JavaScript itself throws. */
function outcomeOfError(name, message) {
  return RUNTIME_ERROR_NAMES.includes(name) || RUNTIME_ERROR_RE.test(manifest.sanitizeMessage(message) || '')
    ? Outcome.ERROR : Outcome.FAIL;
}

/** The errors that a runner gives as a list, as one alone, or not at all. */
function errorList(errors) {
  if (Array.isArray(errors)) {
    return errors;
  }
  return errors ? [errors] : [];
}

function isFailure({ outcome }) {
  return outcome === Outcome.FAIL || outcome === Outcome.ERROR;
}

function hasNumber(entry) {
  return entry.caseIds.length > 0;
}

/** The first of the values that is a text with something in it, or null. */
function firstSet(...values) {
  return values.find((value) => typeof value === 'string' && value.trim().length > 0) || null;
}

function warnOfLost(message, rawFile) {
  manifest.warn(`a failure outside the tests reaches no test with a number, so no result holds it: ${
    [firstSet(rawFile), manifest.sanitizeMessage(message)].filter(Boolean).join(': ')}`);
}

/** A duration that a runner gives, or null when it is no duration. */
function durationOf(value) {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : null;
}

/**
 * What a person set for a reporter: its option, else the environment variable; `framework` is the one of the reporter.
 * @param {?{manifestOut?: string, resultsOut?: string, projectRoot?: string, framework?: string, suite?: string,
 *   variant?: string, toolName?: string, toolVersion?: string}} options
 * @param {{tool: ?string, framework: string}} reporter
 */
function reporterSettings(options, { tool, framework }) {
  const opts = options || {};
  const env = process.env;
  const named = manifest.sanitizeFramework(firstSet(opts.framework, env.VERIDGER_FRAMEWORK)) || framework;
  return {
    manifestOut: firstSet(opts.manifestOut, env.VERIDGER_MANIFEST_OUT),
    resultsOut: firstSet(opts.resultsOut, env.VERIDGER_RESULTS_OUT),
    projectRoot: firstSet(opts.projectRoot, env.VERIDGER_PROJECT_ROOT),
    framework: named,
    suite: manifest.settingName(firstSet(opts.suite, env.VERIDGER_SUITE), 'suite') || named,
    variant: manifest.settingName(firstSet(opts.variant, env.VERIDGER_VARIANT), 'variant'),
    tool: opts.toolName || tool,
    toolVersion: opts.toolVersion || manifest.DEFAULT_TOOL_VERSION
  };
}

/**
 * The tests and the results of one run, as a reporter sees them. The numbers, the kinds and the names come from the source of
 * each test file, so that a run and the static discovery write the same tests.
 */
class RunRecorder {
  /**
   * @param {string} projectRoot
   * @param {string} framework
   */
  constructor(projectRoot, framework) {
    this._projectRoot = projectRoot;
    this._framework = framework;
    this._collection = new manifest.TestCollection();
    this._sources = new Map();
    /** the runs of each test, and the source file and titles it ran under */
    this._runs = new Map();
    this._runCount = 0;
    /** the message of the first failure outside the tests that no test could take, or null */
    this._lostFailure = null;
    try {
      // also for a run without a test file, whose manifest would be written as if all were well
      manifest.validateProjectRoot(projectRoot);
    } catch (refused) {
      this.addProblem(refused.message);
    }
  }

  /** Adds something that keeps the files from being written; the run goes on. */
  addProblem(text) {
    this._collection.addProblem(text);
  }

  /** What the source file declares. A file that cannot be read is a problem of the manifest, not of the tests that ran. */
  sourceOf(rawFile) {
    const key = firstSet(rawFile);
    let source = this._sources.get(key);
    if (source === undefined) {
      try {
        source = discover.loadFileTests(key, { projectRoot: this._projectRoot, framework: this._framework });
      } catch (unreadable) {
        this._collection.addProblem(unreadable.message);
        source = null;
      }
      if (source !== null) {
        source.problems.forEach(({ text, ofKind }) => this._collection.addProblem(text, ofKind));
      }
      this._sources.set(key, source);
    }
    return source;
  }

  /** The test that the source declares for these titles, or null. */
  declared(rawFile, titles) {
    const source = this.sourceOf(rawFile);
    try {
      return source === null ? null : source.find(titles.map((title) => title.trim()));
    } catch (unclear) {
      this._collection.addProblem(unclear.message);
      return null;
    }
  }

  /**
   * Records one run of a test, or that it was skipped: `attempt` as the runner folded it. `partTitles` name the part of the test
   * that ran, when it is a subtest. A test that the source does not show (its title is computed) is known by its titles and has
   * no number. A test is off when its source says so, whatever the runner reports; `isSkipped`, that the runner did not run it,
   * decides only for a test that the source does not show, since a runner says the same of a test that decides to skip.
   *
   * Answers the name of the test and whether it is off. No result may hold the failure of a test that is off, so such a failure
   * counts as one outside the tests, and it does not explain why the file or the suite around the test failed.
   */
  addTest(rawFile, titles, isSkipped, attempt, partTitles = titles) {
    const known = this.declared(rawFile, titles);
    const source = this.sourceOf(rawFile);
    const file = source === null ? manifest.relativePath(rawFile, this._projectRoot) : source.file;
    const isOff = known === null ? isSkipped : known.disabled;
    const entry = this._add(source, {
      name: known ? known.name : discover.testName(file, titles.map((title) => title.trim())),
      caseIds: known ? known.caseIds : [],
      path: manifest.sanitizePath(file),
      disabled: isOff
    }, rawFile, titles);
    this._addRun(entry, partTitles, attempt);
    if (isOff && isFailure(attempt)) {
      this._loseFailure(attempt.message);
      warnOfLost(attempt.message, rawFile);
    }
    return { name: entry.name, isOff };
  }

  _add(source, test, rawFile, titles) {
    // the kind of a file that cannot be read is not missing: the file is the problem
    const entry = this._collection.add({ ...test, kind: source === null ? undefined : source.kind, framework: this._framework });
    if (!this._runs.has(entry)) {
      this._runs.set(entry, { runs: [], places: [] });
    }
    this._runs.get(entry).places.push({ file: firstSet(rawFile), titles });
    return entry;
  }

  _addRun(entry, titles, attempt) {
    if (this._runCount >= manifest.MAX_TESTS) {
      throw new Error(`test result count exceeds limit ${manifest.MAX_TESTS}`);
    }
    this._runCount++;
    const fold = manifest.createFold();
    manifest.addAttemptToFold(fold, attempt);
    this._runs.get(entry).runs.push({ part: discover.testName(null, titles), ...manifest.finalizeFold(fold) });
  }

  /**
   * Records a failure outside the tests: a hook, or a file or a suite that could not run. Every test it stands around gets it
   * as an ERROR, also one that never ran, so that none of them looks passed. `rawFile` null means the whole run; `titles` are
   * the ones of the suite. A test that skipped itself keeps that result, unless no test with a number would show the failure.
   */
  addFailureAround(rawFile, titles, { message, durationMs = null }) {
    const file = firstSet(rawFile);
    const isAround = (place) => (file === null || place.file === file) && titles.every((title, k) => title === place.titles[k]);
    const reached = Array.from(this._runs).filter(([, { places }]) => places.some(isAround)).map(([entry]) => entry);
    const source = file === null ? null : this.sourceOf(file);
    if (source !== null) {
      for (const declared of source.tests) {
        if (titles.every((title, k) => title.trim() === declared.titles[k])) {
          const { name, caseIds, disabled } = declared;
          const known = this._collection.find(name);
          reached.push(known || this._add(source, { name, caseIds, path: manifest.sanitizePath(source.file), disabled }, file,
            declared.titles));
        }
      }
    }
    const isSkipped = ({ runs }) => runs.length > 0 && runs.every(({ outcome }) => outcome === Outcome.SKIP);
    const enabled = Array.from(new Set(reached)).filter((entry) => !entry.disabled);
    const ran = enabled.filter((entry) => !isSkipped(this._runs.get(entry)));
    const failed = ran.some(hasNumber) ? ran : enabled;
    if (failed.length === 0) {
      this._loseFailure(message);
    }
    this._addErrors(failed, message, durationMs);
    if (!failed.some(hasNumber)) {
      warnOfLost(message, rawFile);
    }
  }

  /** Keeps a failure that no test can take for the end of the run. */
  _loseFailure(message) {
    if (this._lostFailure === null) {
      this._lostFailure = message || 'a failure outside the tests';
    }
  }

  _addErrors(entries, message, durationMs) {
    for (const entry of entries) {
      this._runs.get(entry).runs.push({
        part: OUTSIDE_PART,
        outcome: Outcome.ERROR,
        flaky: false,
        attempts: 0,
        durationMs: durationMs === null ? null : Math.round(durationMs),
        message: manifest.sanitizeMessage(message)
      });
    }
  }

  /**
   * Ends the run, so that one that failed or was stopped never looks like one in which everything passed. `failure` is what the
   * runner says of the run as a whole, or null:
   *  - RunFailure.STOPPED: the run is not complete, so every test that did not fail is an ERROR,
   *  - RunFailure.OWN: the run itself failed, so the same holds unless a test with a number failed,
   *  - RunFailure.OF_TESTS: something in the run failed, which any failed test explains, also one without a number. A reporter
   *    says so only when the runner gives no sign of another failure: it records each of those by itself.
   * A failure that reached no test counts as one of the run itself.
   * @param {?{kind: string, message: string}} failure
   */
  endRun(failure) {
    let ending = failure;
    if (this._lostFailure !== null && (failure === null || failure.kind === RunFailure.OF_TESTS)) {
      ending = { kind: RunFailure.OWN, message: this._lostFailure };
    }
    if (ending === null) {
      return;
    }
    const { kind, message } = ending;
    const enabled = Array.from(this._runs.keys()).filter((entry) => !entry.disabled);
    const hasFailed = (entry) => this._runs.get(entry).runs.some(isFailure);
    const isExplained = enabled.some((entry) => hasFailed(entry) && (kind === RunFailure.OF_TESTS || hasNumber(entry)));
    if (kind === RunFailure.STOPPED || !isExplained) {
      this._addErrors(enabled.filter((entry) => !hasFailed(entry)), message, null);
      if (!enabled.some(hasNumber)) {
        warnOfLost(message, null);
      }
    }
  }

  /** Whether the source declares a test in the suite with these titles. */
  declaresTestsIn(rawFile, titles) {
    const source = this.sourceOf(rawFile);
    return source !== null && source.tests.some((declared) => declared.titles.length > titles.length
      && titles.every((title, k) => title.trim() === declared.titles[k]));
  }

  /** Records every test that the source declares in a suite as skipped, for a runner that reports the suite alone. */
  addSkippedSuite(rawFile, titles, message) {
    const source = this.sourceOf(rawFile);
    for (const declared of source === null ? [] : source.tests) {
      if (titles.every((title, k) => title.trim() === declared.titles[k])) {
        this.addTest(rawFile, declared.titles, true, { outcome: Outcome.SKIP, message });
      }
    }
  }

  /** The tests seen, as the manifest lists them. */
  get tests() {
    return this._collection.tests;
  }

  /** The result of every case, in the order of the tests: `[case id, result]`. A test that is off is in the manifest alone. */
  get results() {
    return Array.from(this._runs).filter(([entry, { runs }]) => !entry.disabled && runs.length > 0)
      .flatMap(([entry, { runs }]) => entry.caseIds.map((caseId) => [caseId, manifest.resultOfRuns(runs)]));
  }

  /** Writes the files that are set. Throws, and writes neither, when what the tests declare has a problem. */
  write({ manifestOut, resultsOut, tool, toolVersion, suite, variant }) {
    this._collection.requireNoProblems(Boolean(manifestOut));
    const header = manifest.formatHeaderLine({ tool, toolVersion, suite, variant });
    if (manifestOut) {
      manifest.writeNdjsonAtomically(manifestOut, [header, ...this.tests.map((test) => manifest.formatTestLine(test))]);
    }
    if (resultsOut) {
      manifest.writeNdjsonAtomically(resultsOut,
        [header, ...this.results.map(([caseId, result]) => manifest.formatResultLine(caseId, result))]);
      const unnumbered = this.tests.filter((test) => test.caseIds.length === 0).length;
      if (unnumbered > 0) {
        manifest.warn(`${unnumbered} of ${this.tests.length} tests have no test case number, so no result is recorded for them`);
      }
    }
  }
}

/**
 * Writes the files of a run that is over; answers the error when they could not be written, or null. The results of the tests
 * stay as they are, but the process ends with a failure: a missing manifest never passes unseen.
 */
function writeRun(recorder, settings) {
  try {
    recorder.write(settings);
    return null;
  } catch (refused) {
    manifest.warn(refused.message);
    process.exitCode = 1;
    return refused;
  }
}

module.exports = {
  INTERRUPTED, NOT_FINISHED, RunFailure, RunRecorder, reporterSettings, durationOf, errorList, outcomeOfError, writeRun
};
