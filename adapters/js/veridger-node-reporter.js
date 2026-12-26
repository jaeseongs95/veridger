// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const path = require('node:path');
const manifest = require('./veridger-manifest.js');
const {
  INTERRUPTED, NOT_FINISHED, RunFailure, RunRecorder, durationOf, reporterSettings, writeRun
} = require('./veridger-run-recorder.js');

/** The failure of a test that whatever is around it left before its end. */
const CANCELLED_BY_PARENT = 'cancelledByParent';
/** The failures of a test that something stopped; it failed no assertion. */
const STOPPED_FAILURES = new Set(['testAborted', CANCELLED_BY_PARENT]);

function failureTypeOf({ details }) {
  return String((details && details.error && details.error.failureType) || '');
}

function classifyNodeError(details) {
  const err = details && details.error ? details.error : null;
  if (!err) {
    return { outcome: 'FAIL', message: null };
  }
  const cause = err.cause && typeof err.cause === 'object' ? err.cause : err;
  const name = String(cause.name || err.name || '');
  const code = String(cause.code || err.code || '');
  const failureType = failureTypeOf({ details });
  const msg = typeof cause.message === 'string' && cause.message.trim().length > 0
    ? cause.message
    : manifest.errorText(err);
  if (failureType === 'hookFailed' || STOPPED_FAILURES.has(failureType)) {
    return { outcome: 'ERROR', message: msg };
  }
  if (code === 'ERR_ASSERTION' || name === 'AssertionError') {
    return { outcome: 'FAIL', message: msg };
  }
  if (name === 'ReferenceError' || name === 'TypeError' || name === 'SyntaxError' || name === 'RangeError') {
    return { outcome: 'ERROR', message: msg };
  }
  return { outcome: 'FAIL', message: msg };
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
    return { outcome: 'SKIP', durationMs, message: reason };
  }
  return type === 'test:pass' ? { outcome: 'PASS', durationMs } : { ...classifyNodeError(data.details), durationMs };
}

/** Whether a `test:coverage` event tells of a coverage below its threshold: that fails the run and says nothing of a test. */
function isBelowThreshold({ summary }) {
  const { totals, thresholds } = summary || {};
  return Boolean(totals && thresholds) && [['Line', 'line'], ['Branch', 'branch'], ['Function', 'function']]
    .some(([total, threshold]) => totals[`covered${total}Percent`] < thresholds[threshold]);
}

/** Records the events of `node:test`: it keeps the open suites and the results, never the events. */
class NodeTestCollector {
  /** @param {RunRecorder} recorder */
  constructor(recorder) {
    this._recorder = recorder;
    /** the open tests and suites of each file, each with its nesting */
    this._stacks = new Map();
    /** the message for each file whose process ended before its tests did */
    this._endedFiles = new Map();
    this._hasFailed = false;
    this._hasSummary = false;
    this._isStopped = false;
    this._isBelowThreshold = false;
  }

  processEvent(event) {
    const type = event && event.data ? event.type : null;
    if (type === 'test:start') {
      this._start(event.data);
    } else if (type === 'test:pass' || type === 'test:fail') {
      this._end(type, event.data);
    } else if (type === 'test:interrupted') {
      this._isStopped = true;
    } else if (type === 'test:coverage') {
      this._isBelowThreshold = this._isBelowThreshold || isBelowThreshold(event.data);
    } else if (type === 'test:summary') {
      // an error after the end of the test that made it fails the run, and no event of a test tells of it
      this._hasSummary = true;
      this._hasFailed = this._hasFailed || (event.data.success === false && !this._isBelowThreshold);
    }
  }

  /**
   * Ends the run: a failure that reached no test is one of the whole run. A test that is still open had no time to end, so the run
   * was stopped. A process that ended before the tests of its file did says nothing of the other files. The versions of Node.js
   * without `test:summary` tell of an error outside the tests by the exit code alone.
   */
  finish(exitCode) {
    this._hasFailed = this._hasFailed || (!this._hasSummary && Boolean(exitCode));
    for (const [file, open] of this._stacks) {
      this._isStopped = this._isStopped || open.length > 0;
      this._leaveOpen(file, open, 0);
    }
    this._endedFiles.forEach((message, file) => this._recorder.addFailureAround(file, [], { message }));
    if (this._isStopped) {
      this._recorder.endRun({ kind: RunFailure.STOPPED, message: INTERRUPTED });
    } else {
      this._recorder.endRun(this._hasFailed ? { kind: RunFailure.OF_TESTS, message: 'the run failed outside its tests' } : null);
    }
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
    this._hasFailed = this._hasFailed || (type === 'test:fail' && attempt.outcome !== 'SKIP');
    const isHookFailure = type === 'test:fail' && failureTypeOf(data) === 'hookFailed';
    // a failure that a child explains is recorded there
    const isExplained = type === 'test:pass' || (Boolean(frame) && frame.hasFailedChild && !isHookFailure);
    if (file !== null && titles.length === 1 && path.resolve(titles[0]) === path.resolve(file)) {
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
      if (attempt.outcome === 'SKIP') {
        this._recorder.addSkippedSuite(file, titles, attempt.message);
      } else if (!isExplained) {
        this._recorder.addFailureAround(file, titles, attempt);
      }
      return;
    }
    // a test with subtests has their results, and one of its own only when it failed by itself
    if (!hasChildren || !isExplained) {
      const entry = this._recorder.addTest(file, testTitles || titles, attempt.outcome === 'SKIP');
      this._recorder.addRun(entry, titles, attempt);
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
