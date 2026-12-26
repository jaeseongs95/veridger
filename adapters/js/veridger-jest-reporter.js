// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');
const {
  INTERRUPTED, NOT_FINISHED, RunFailure, RunRecorder, durationOf, reporterSettings, writeRun
} = require('./veridger-run-recorder.js');

/** The words of Jest for a test that was skipped, by its source, by a filter or by itself. */
const SKIPPED_STATUSES = new Set(['pending', 'skipped', 'disabled', 'todo']);

function isDisabledStatus(status) {
  return SKIPPED_STATUSES.has(status);
}

function classifyFailureOutcome(assertionResult) {
  const details = Array.isArray(assertionResult.failureDetails) ? assertionResult.failureDetails : [];
  for (const detail of details) {
    if (detail && typeof detail === 'object') {
      if (detail.matcherResult) {
        return 'FAIL';
      }
      const name = detail.name || (detail.error && detail.error.name);
      if (name === 'SyntaxError' || name === 'ReferenceError' || name === 'TypeError' || name === 'RangeError') {
        return 'ERROR';
      }
    }
  }
  const messages = Array.isArray(assertionResult.failureMessages) ? assertionResult.failureMessages : [];
  if (messages.length > 0 && typeof messages[0] === 'string') {
    const first = manifest.sanitizeMessage(messages[0]) || '';
    if (/^(?:ReferenceError|TypeError|SyntaxError|RangeError):/.test(first)) {
      return 'ERROR';
    }
  }
  return 'FAIL';
}

/** The titles of the describe blocks around a test and its own, or its full name when Jest gives no title. */
function titlesOfAssertion(assertionResult) {
  if (typeof assertionResult.title !== 'string') {
    return [String(assertionResult.fullName)];
  }
  const ancestors = Array.isArray(assertionResult.ancestorTitles) ? assertionResult.ancestorTitles : [];
  return [...ancestors.map(String), assertionResult.title];
}

function firstOf(list) {
  return Array.isArray(list) && list.length > 0 ? list[0] : null;
}

/** One run of a test as an attempt; Jest has already folded its retries (`invocations`, `retryReasons`). */
function attemptOf(assertion) {
  const { status } = assertion;
  const invocations = Number.isInteger(assertion.invocations) && assertion.invocations > 0 ? assertion.invocations : 1;
  const retryReasonsCount = Array.isArray(assertion.retryReasons) ? assertion.retryReasons.length : 0;
  const durationMs = durationOf(assertion.duration);
  if (status === 'passed') {
    const flaky = invocations > 1 || retryReasonsCount > 0;
    return {
      outcome: 'PASS',
      flaky,
      attempts: flaky ? Math.max(2, invocations, retryReasonsCount + 1) : 1,
      durationMs,
      message: flaky ? firstOf(assertion.retryReasons) || firstOf(assertion.failureMessages) : null
    };
  }
  if (status === 'failed') {
    return {
      outcome: classifyFailureOutcome(assertion),
      attempts: Math.max(1, invocations, retryReasonsCount + 1),
      durationMs,
      message: firstOf(assertion.failureMessages)
    };
  }
  return isDisabledStatus(status) ? { outcome: 'SKIP', durationMs, message: `skipped (${status})` }
    : { outcome: 'ERROR', durationMs, message: NOT_FINISHED };
}

/**
 * The error of a test file outside its tests, or null: `testExecError`, or the `failureMessage` of the file when none of its
 * tests failed, which then speaks of the file itself. An execution error with no text of its own takes that message too.
 */
function fileFailure(testResult, assertions) {
  const { testExecError, failureMessage } = testResult;
  const fileMessage = typeof failureMessage === 'string' && failureMessage.trim().length > 0 ? failureMessage : null;
  if (testExecError) {
    const saysSomething = typeof testExecError !== 'object'
      || [testExecError.message, testExecError.stack].some((text) => typeof text === 'string' && text.trim().length > 0);
    return saysSomething || fileMessage === null ? testExecError : fileMessage;
  }
  return assertions.some((assertion) => assertion.status === 'failed') ? null : fileMessage;
}

/** Whether test files are left that Jest never ran: with `bail` it ends the run at a failed test, and does not call it interrupted. */
function hasFilesLeft({ numTotalTestSuites, numPassedTestSuites, numFailedTestSuites, numPendingTestSuites }) {
  return numTotalTestSuites > numPassedTestSuites + numFailedTestSuites + numPendingTestSuites;
}

/**
 * What the end of a run tells of a failure, or null: Jest counts the failed tests and files, and names the run that it broke off.
 * Its `success` says nothing here: it is false in every run until the reporters are done. A snapshot that does not match fails
 * its test, but obsolete snapshots fail the run alone.
 */
function runFailure(results) {
  if (!results) {
    return null;
  }
  if (results.wasInterrupted) {
    return { kind: RunFailure.STOPPED, message: INTERRUPTED };
  }
  if (results.runExecError) {
    return { kind: RunFailure.OWN, message: manifest.errorText(results.runExecError, 'the run failed without an error message') };
  }
  if (hasFilesLeft(results)) {
    return { kind: RunFailure.STOPPED, message: 'the run stopped before all test files had run' };
  }
  const message = 'the run failed, and no test says why';
  const { snapshot } = results;
  if (snapshot && snapshot.failure && !(snapshot.unmatched > 0)) {
    return { kind: RunFailure.OWN, message };
  }
  const hasFailed = results.numFailedTests > 0 || results.numFailedTestSuites > 0 || results.numRuntimeErrorTestSuites > 0
    || Boolean(snapshot && snapshot.failure);
  return hasFailed ? { kind: RunFailure.OF_TESTS, message } : null;
}

/** Dormant unless a manifest or a results file is set, by an option or an environment variable. */
class VeridgerJestReporter {
  constructor(globalConfig, reporterOptions) {
    this._settings = reporterSettings(reporterOptions, { tool: 'veridger-jest-reporter', framework: 'jest' });
    this._projectRoot = this._settings.projectRoot || (globalConfig && globalConfig.rootDir) || process.cwd();
    this._enabled = Boolean(this._settings.manifestOut || this._settings.resultsOut);
    this._lastError = null;
    this.onRunStart();
  }

  onRunStart() {
    this._recorder = new RunRecorder(this._projectRoot, this._settings.framework);
    this._lastError = null;
  }

  onTestFileResult(_test, testResult) {
    if (!this._enabled || !testResult) {
      return;
    }
    const file = testResult.testFilePath;
    const assertions = Array.isArray(testResult.testResults) ? testResult.testResults : [];
    for (const assertion of assertions) {
      const titles = titlesOfAssertion(assertion);
      const entry = this._recorder.addTest(file, titles, isDisabledStatus(assertion.status));
      this._recorder.addRun(entry, titles, attemptOf(assertion));
    }
    // a hook that throws (`afterAll`) or a file that cannot run is recorded even when its tests passed
    const failure = fileFailure(testResult, assertions);
    if (failure !== null) {
      this._recorder.addFailureAround(file, [], {
        message: manifest.errorText(failure, 'the test file failed without an error message')
      });
    }
  }

  onRunComplete(_contexts, results) {
    if (this._enabled) {
      this._recorder.endRun(runFailure(results));
      this._lastError = writeRun(this._recorder, this._settings);
    }
  }

  /** Jest ends with a failure when a reporter answers an error here. */
  getLastError() {
    return this._lastError || undefined;
  }
}

module.exports = VeridgerJestReporter;
