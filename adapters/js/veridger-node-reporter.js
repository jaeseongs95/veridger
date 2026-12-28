// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const path = require('node:path');
const manifest = require('./veridger-manifest.js');
const {
  INTERRUPTED, NOT_FINISHED, RunFailure, RunRecorder, durationOf, outcomeOfError, reporterSettings, writeRun
} = require('./veridger-run-recorder.js');

const { Outcome, memberOf } = manifest;

/** The failure of a test that whatever is around it left before its end. */
const CANCELLED_BY_PARENT = 'cancelledByParent';
/** The failures of a test that something stopped; it failed no assertion. */
const STOPPED_FAILURES = new Set(['testAborted', CANCELLED_BY_PARENT]);
/** The exit code of a process in which a test failed. Any other one but 0 comes from something else. */
const TESTS_FAILED = 1;

/** A name or a code that an error gives; anything but a text says nothing. */
function textOf(value) {
  return typeof value === 'string' ? value : '';
}

function failureTypeOf({ details }) {
  return textOf(memberOf(memberOf(details, 'error'), 'failureType'));
}

function classifyNodeError(details) {
  const err = details && details.error ? details.error : null;
  if (!err) {
    return { outcome: Outcome.FAIL, message: null };
  }
  const given = memberOf(err, 'cause');
  const cause = given && typeof given === 'object' ? given : err;
  const name = textOf(memberOf(cause, 'name')) || textOf(memberOf(err, 'name'));
  const code = textOf(memberOf(cause, 'code')) || textOf(memberOf(err, 'code'));
  const failureType = failureTypeOf({ details });
  const said = textOf(memberOf(cause, 'message'));
  const msg = said.trim().length > 0 ? said : manifest.errorText(err);
  if (failureType === 'hookFailed' || STOPPED_FAILURES.has(failureType)) {
    return { outcome: Outcome.ERROR, message: msg };
  }
  if (code === 'ERR_ASSERTION' || name === 'AssertionError') {
    return { outcome: Outcome.FAIL, message: msg };
  }
  return { outcome: outcomeOfError(name, msg), message: msg };
}

/** The reason of a skipped test, or null when it ran: node:test gives a text or true, and an empty text is no mark. */
function skipReason({ skip, todo }) {
  if (!skip && !todo) {
    return null;
  }
  return [skip, todo].find((text) => typeof text === 'string' && text.trim().length > 0) || (skip ? 'skipped' : 'todo');
}

/** One finished test as an attempt; node:test tries no test again. */
function attemptOf(type, data) {
  const durationMs = durationOf((data.details || {}).duration_ms);
  const reason = skipReason(data);
  if (reason !== null) {
    return { outcome: Outcome.SKIP, durationMs, message: reason };
  }
  return type === 'test:pass' ? { outcome: Outcome.PASS, durationMs } : { ...classifyNodeError(data.details), durationMs };
}

/** Whether a `test:coverage` event tells of a coverage below its threshold: that fails the run and says nothing of a test. */
function isBelowThreshold({ summary }) {
  const { totals, thresholds } = summary || {};
  return Boolean(totals && thresholds) && [['Line', 'line'], ['Branch', 'branch'], ['Function', 'function']]
    .some(([total, threshold]) => totals[`covered${total}Percent`] < thresholds[threshold]);
}

/** Whether an event of a test speaks of a test file as a whole: node:test has an entry for each file that it runs in a process. */
function isOfFile({ file, name, nesting }) {
  return typeof file === 'string' && file.length > 0 && !(nesting > 0) && path.resolve(String(name)) === path.resolve(file);
}

/** Whether a `test:diagnostic` event comes from the run or the process of a file, and not from a test, which has a place in its file. */
function isOfRun({ nesting, line, column }) {
  return !(nesting > 0) && (line === undefined || (line === 1 && column === 1));
}

/**
 * Records the events of `node:test`: it keeps the open suites and the results, never the events.
 *
 * A run failed when its summary, its exit code or a failed test says so, and that alone says nothing of the cause. node:test
 * tells of each cause apart, and each is recorded by itself, so that none of them hides another:
 *  - a test or a suite that failed: `test:fail`,
 *  - an error that belongs to no test that was running, such as one after the end of its test: a `test:diagnostic` of the run,
 *  - a process that ended before its tests did: its file has a `test:complete` and no summary,
 *  - a process that something else ended: its exit code, or the signal,
 *  - a coverage below its threshold, which says nothing of a test: `test:coverage`.
 * What is left without a cause is a failure of the whole run.
 */
class NodeTestCollector {
  /** @param {RunRecorder} recorder */
  constructor(recorder) {
    this._recorder = recorder;
    /** the open tests and suites of each file, each with its nesting */
    this._stacks = new Map();
    /** the message for each file whose process ended before its tests did */
    this._endedFiles = new Map();
    /** how the process of each file ended: its error or null, by the resolved path */
    this._processes = new Map();
    /** the files that have a result of their own, by the resolved path */
    this._filesWithResult = new Set();
    /** the files whose process gave a summary, by the resolved path */
    this._filesWithSummary = new Set();
    /** what the run or the process of a file said of a problem of its own: the file, or null, and the message */
    this._problems = [];
    this._hasFailed = false;
    this._hasSummaries = false;
    this._isEnded = false;
    this._isStopped = false;
    this._isBelowThreshold = false;
  }

  processEvent(event) {
    const data = event && event.data;
    if (!data) {
      return;
    }
    switch (event.type) {
      case 'test:start':
        this._start(data);
        break;
      case 'test:pass':
      case 'test:fail':
        this._end(event.type, data);
        break;
      case 'test:complete':
        if (isOfFile(data)) {
          this._processes.set(path.resolve(data.file), { file: data.file, error: (data.details && data.details.error) || null });
        }
        break;
      case 'test:diagnostic':
        this._diagnose(data);
        break;
      case 'test:interrupted':
        this._isStopped = true;
        break;
      case 'test:coverage':
        this._isBelowThreshold = this._isBelowThreshold || isBelowThreshold(data);
        break;
      case 'test:summary':
        this._summarize(data);
        break;
      default:
    }
  }

  /** The summary of the process of one file names the file; the one of a run of several processes, which is its end, names none. */
  _summarize({ file, success }) {
    this._hasSummaries = true;
    this._hasFailed = this._hasFailed || success === false;
    if (typeof file === 'string') {
      this._filesWithSummary.add(path.resolve(file));
    } else {
      this._isEnded = true;
    }
  }

  /** The run ends with its counts, the duration as the last one, in every version of Node.js; the ones of a single file are not sent on. */
  _diagnose(data) {
    // a test may hand t.diagnostic() any value, also one whose getters or text throw
    const message = manifest.errorText(memberOf(data, 'message'), '');
    if (!isOfRun(data)) {
      return;
    }
    if (message.startsWith('duration_ms ')) {
      this._isEnded = true;
    } else if (/^(?:Error|Warning): /.test(message) && !message.includes(' coverage does not meet threshold ')) {
      this._problems.push({ file: data.file || null, message });
    }
  }

  /**
   * Ends the run. A test that is still open had no time to end, and neither had a run without its end, so they were stopped. A
   * process that ended before the tests of its file did says nothing of the other files.
   */
  finish(exitCode) {
    const code = Number(exitCode || 0);
    this._hasFailed = this._hasFailed || code !== 0;
    this._isStopped = this._isStopped || !this._isEnded;
    for (const [file, open] of this._stacks) {
      this._isStopped = this._isStopped || open.length > 0;
      this._leaveOpen(file, open, 0);
    }
    this._endedFiles.forEach((message, file) => this._recorder.addFailureAround(file, [], { message }));
    if (this._hasFailed) {
      this._problems.forEach(({ file, message }) => this._recorder.addFailureAround(file, [], { message }));
    }
    this._addProcessFailures();
    this._recorder.endRun(this._endingOf(code));
  }

  /**
   * Fails the files whose process ended in another way than by the end of its tests. node:test gives a file no result when a test
   * of it had one, unless the process failed though no test did, so nothing else tells of such an end. Versions of Node.js without
   * `test:summary` do not tell whether a process came to its end.
   */
  _addProcessFailures() {
    for (const [key, { file, error }] of this._processes) {
      const { exitCode, signal } = error || {};
      let message = null;
      if (this._filesWithResult.has(key)) {
        continue;
      }
      if (signal) {
        message = `the signal ${signal} ended the process of the test file`;
      } else if (exitCode && exitCode !== TESTS_FAILED) {
        message = `the process of the test file ended with the exit code ${exitCode}`;
      } else if (this._hasSummaries && !this._filesWithSummary.has(key)) {
        message = 'the process of the test file ended before its tests did';
      }
      if (message !== null) {
        this._recorder.addFailureAround(file, [], { message });
      }
    }
  }

  /** What the end of the run tells of a failure, or null. */
  _endingOf(code) {
    if (this._isStopped) {
      return { kind: RunFailure.STOPPED, message: INTERRUPTED };
    }
    if (code !== 0 && code !== TESTS_FAILED) {
      return { kind: RunFailure.OWN, message: `the run ended with the exit code ${code}` };
    }
    return this._hasFailed && !this._isBelowThreshold
      ? { kind: RunFailure.OF_TESTS, message: 'the run failed outside its tests' } : null;
  }

  /** The file, the nesting and the open tests of an event of a test. */
  _placeOf(data) {
    const file = typeof data.file === 'string' && data.file.length > 0 ? data.file : null;
    if (!this._stacks.has(file)) {
      this._stacks.set(file, []);
    }
    return { file, open: this._stacks.get(file), nesting: Number.isInteger(data.nesting) && data.nesting >= 0 ? data.nesting : 0 };
  }

  /** Fails the open tests from this nesting on: node:test goes on to the next test only when the one before it has ended. */
  _leaveOpen(file, open, fromNesting) {
    while (open.length > 0 && open[open.length - 1].nesting >= fromNesting) {
      const { name, nesting } = open[open.length - 1];
      this._end('test:fail', { name, nesting, file, details: { error: { failureType: CANCELLED_BY_PARENT, message: NOT_FINISHED } } });
    }
  }

  _start(data) {
    const { file, open, nesting } = this._placeOf(data);
    this._leaveOpen(file, open, nesting);
    if (open.length > 0) {
      open[open.length - 1].hasChildren = true;
    }
    open.push({ name: String(data.name), nesting, hasChildren: false, hasFailedChild: false });
  }

  _end(type, data) {
    const { file, open, nesting } = this._placeOf(data);
    this._leaveOpen(file, open, nesting + 1);
    const frame = open.length > 0 && open[open.length - 1].nesting === nesting ? open.pop() : null;
    this._finish(type, data, file, [...open.map(({ name }) => name), String(data.name)], frame);
    if (type === 'test:fail' && open.length > 0) {
      open[open.length - 1].hasFailedChild = true;
    }
    if (type === 'test:fail' && nesting === 0 && file !== null && failureTypeOf(data) === CANCELLED_BY_PARENT
      && !this._endedFiles.has(file)) {
      // nothing is around a test of this nesting but the process of its file
      this._endedFiles.set(file, attemptOf(type, data).message);
    }
  }

  _finish(type, data, file, titles, frame) {
    const attempt = attemptOf(type, data);
    this._hasFailed = this._hasFailed || (type === 'test:fail' && attempt.outcome !== Outcome.SKIP);
    const isHookFailure = type === 'test:fail' && failureTypeOf(data) === 'hookFailed';
    // a failure that a child explains is recorded there
    const isExplained = type === 'test:pass' || (Boolean(frame) && frame.hasFailedChild && !isHookFailure);
    if (titles.length === 1 && isOfFile(data)) {
      this._filesWithResult.add(path.resolve(file));
      // the entry of the file itself, which is no test: it fails when the file cannot be loaded, and when the run is stopped
      this._isStopped = this._isStopped || STOPPED_FAILURES.has(failureTypeOf(data));
      if (!isExplained) {
        this._recorder.addFailureAround(file, [], attempt);
      }
      return;
    }
    const testTitles = this._titlesOfTest(file, titles);
    const hasChildren = Boolean(frame) && frame.hasChildren;
    // a suite whose hook failed may end before a test in it has started, and older versions of Node.js do not call it a suite
    const { type: reportedType } = data.details || {};
    const isSuite = reportedType === 'suite' || (reportedType === undefined && isHookFailure);
    if (testTitles === null && (hasChildren || isSuite || this._recorder.declaresTestsIn(file, titles))) {
      if (attempt.outcome === Outcome.SKIP) {
        this._recorder.addSkippedSuite(file, titles, attempt.message);
      } else if (!isExplained) {
        this._recorder.addFailureAround(file, titles, attempt);
      }
      return;
    }
    // a test with subtests has their results, and one of its own only when it failed by itself
    if (!hasChildren || !isExplained) {
      this._recorder.addTest(file, testTitles || titles, attempt.outcome === Outcome.SKIP, attempt, titles);
    }
  }

  /**
   * The titles of the declared test that a result belongs to: its own, or the ones of the test around it, whose subtests the
   * source does not declare as tests. Null when the source shows neither.
   */
  _titlesOfTest(file, titles) {
    for (let length = titles.length; length > 0; length--) {
      const around = titles.slice(0, length);
      if (this._recorder.declared(file, around) !== null) {
        return around;
      }
    }
    return null;
  }
}

/** Records an iterable of `node:test` reporter events; answers the recorder with its tests and results. */
function collectNodeTestEvents(events, options) {
  const { projectRoot, framework } = reporterSettings(options, { tool: null, framework: 'node-test' });
  const recorder = new RunRecorder(projectRoot || process.cwd(), framework);
  const collector = new NodeTestCollector(recorder);
  for (const event of events) {
    collector.processEvent(event);
  }
  collector.finish();
  return recorder;
}

/**
 * Custom Node.js test runner reporter (`node --test --test-reporter=./adapters/js/veridger-node-reporter.js`).
 * Dormant unless VERIDGER_MANIFEST_OUT or VERIDGER_RESULTS_OUT is configured. Zero network calls.
 */
async function* veridgerNodeReporter(source) {
  const settings = reporterSettings(null, { tool: 'veridger-node-reporter', framework: 'node-test' });
  const isEnabled = Boolean(settings.manifestOut || settings.resultsOut);
  const recorder = new RunRecorder(settings.projectRoot || process.cwd(), settings.framework);
  const collector = new NodeTestCollector(recorder);
  for await (const event of source) {
    if (isEnabled) {
      collector.processEvent(event);
    }
  }
  if (isEnabled) {
    collector.finish(process.exitCode);
    writeRun(recorder, settings);
    yield '';
  }
}

veridgerNodeReporter.collectNodeTestEvents = collectNodeTestEvents;

module.exports = veridgerNodeReporter;
