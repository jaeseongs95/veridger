// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const path = require('node:path');
const manifest = require('./veridger-manifest.js');
const { RunFailure, RunRecorder, durationOf, reporterSettings, writeRun } = require('./veridger-run-recorder.js');

function classifyNodeError(details) {
  const err = details && details.error ? details.error : null;
  if (!err) {
    return { outcome: 'FAIL', message: null };
  }
  const cause = err.cause && typeof err.cause === 'object' ? err.cause : err;
  const name = String(cause.name || err.name || '');
  const code = String(cause.code || err.code || '');
  const failureType = String(err.failureType || '');
  const msg = typeof cause.message === 'string' && cause.message.trim().length > 0
    ? cause.message
    : manifest.errorText(err);
  if (failureType === 'hookFailed') {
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

/** Records the events of `node:test`: it keeps the open suites and the results, never the events. */
class NodeTestCollector {
  /** @param {RunRecorder} recorder */
  constructor(recorder) {
    this._recorder = recorder;
    /** the open tests and suites of each file */
    this._stacks = new Map();
    this._hasFailed = false;
  }

  processEvent(event) {
    const type = event && event.data ? event.type : null;
    if (type !== 'test:start' && type !== 'test:pass' && type !== 'test:fail') {
      return;
    }
    const { data } = event;
    const file = typeof data.file === 'string' && data.file.length > 0 ? data.file : null;
    if (!this._stacks.has(file)) {
      this._stacks.set(file, []);
    }
    const open = this._stacks.get(file);
    const nesting = Number.isInteger(data.nesting) && data.nesting >= 0 ? data.nesting : 0;
    let frame = null;
    while (open.length > nesting) {
      frame = open.pop();
    }
    if (type === 'test:start') {
      if (open.length > 0) {
        open[open.length - 1].hasChildren = true;
      }
      open.push({ name: String(data.name), hasChildren: false, hasFailedChild: false });
      return;
    }
    this._finish(type, data, file, [...open.map(({ name }) => name), String(data.name)], frame);
    if (type === 'test:fail' && open.length > 0) {
      open[open.length - 1].hasFailedChild = true;
    }
  }

  /** Ends the run: a failure that reached no test is one of the whole run. */
  finish() {
    this._recorder.endRun(this._hasFailed ? { kind: RunFailure.OF_TESTS, message: 'the run failed outside its tests' } : null);
  }

  _finish(type, data, file, titles, frame) {
    const attempt = attemptOf(type, data);
    this._hasFailed = this._hasFailed || (type === 'test:fail' && attempt.outcome !== 'SKIP');
    const error = (data.details || {}).error;
    const isHookFailure = type === 'test:fail' && Boolean(error) && error.failureType === 'hookFailed';
    // a failure that a child explains is recorded there
    const isExplained = type === 'test:pass' || (Boolean(frame) && frame.hasFailedChild && !isHookFailure);
    if (file !== null && titles.length === 1 && path.resolve(titles[0]) === path.resolve(file)) {
      // the entry of the file itself, which is no test: it fails when the file cannot be loaded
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
    collector.finish();
    writeRun(recorder, settings);
    yield '';
  }
}

veridgerNodeReporter.collectNodeTestEvents = collectNodeTestEvents;

module.exports = veridgerNodeReporter;
