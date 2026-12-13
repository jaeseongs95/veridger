// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');

const DEFAULT_TOOL = 'veridger-jest-reporter';
const DEFAULT_FRAMEWORK = 'jest';

function isDisabledStatus(status) {
  return status === 'pending' || status === 'disabled' || status === 'todo';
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

function buildAssertionKey(assertionResult) {
  if (typeof assertionResult.fullName === 'string' && assertionResult.fullName.trim().length > 0) {
    return manifest.normalizeKey(assertionResult.fullName);
  }
  const ancestors = Array.isArray(assertionResult.ancestorTitles) ? assertionResult.ancestorTitles : [];
  const parts = ancestors.filter((s) => typeof s === 'string' && s.trim().length > 0);
  if (typeof assertionResult.title === 'string' && assertionResult.title.trim().length > 0) {
    parts.push(assertionResult.title.trim());
  }
  return manifest.normalizeKey(parts.join(' '));
}

function extractRetryMessage(assertionResult) {
  if (Array.isArray(assertionResult.retryReasons) && assertionResult.retryReasons.length > 0) {
    return manifest.sanitizeMessage(assertionResult.retryReasons[0]);
  }
  if (Array.isArray(assertionResult.failureMessages) && assertionResult.failureMessages.length > 0) {
    return manifest.sanitizeMessage(assertionResult.failureMessages[0]);
  }
  return null;
}

class VeridgerJestReporter {
  constructor(globalConfig, reporterOptions) {
    const opts = reporterOptions || {};
    this._manifestOut = opts.manifestOut || process.env.VERIDGER_MANIFEST_OUT || null;
    this._resultsOut = opts.resultsOut || process.env.VERIDGER_RESULTS_OUT || null;
    this._projectRoot = opts.projectRoot
      || process.env.VERIDGER_PROJECT_ROOT
      || (globalConfig && globalConfig.rootDir)
      || process.cwd();
    this._framework = manifest.sanitizeFramework(opts.framework || process.env.VERIDGER_FRAMEWORK || DEFAULT_FRAMEWORK);
    this._toolName = opts.toolName || DEFAULT_TOOL;
    this._toolVersion = opts.toolVersion || manifest.DEFAULT_TOOL_VERSION;
    this._cases = new Map();
    this._folds = new Map();
  }

  onRunStart() {
    this._cases.clear();
    this._folds.clear();
  }

  onTestFileResult(_test, testResult) {
    if (!this._manifestOut && !this._resultsOut) {
      return;
    }
    if (!testResult) {
      return;
    }
    const relPath = manifest.sanitizePath(testResult.testFilePath, this._projectRoot);
    const assertions = Array.isArray(testResult.testResults) ? testResult.testResults : [];

    if (assertions.length === 0 && testResult.testExecError) {
      const key = manifest.normalizeKey(relPath || 'jest-file-error');
      this._recordCase(key, relPath || key, relPath, [], false);
      const errMsg = testResult.testExecError.message || String(testResult.testExecError);
      this._recordAttempt(key, {
        outcome: 'ERROR',
        flaky: false,
        attempts: 1,
        durationMs: null,
        message: errMsg
      });
      return;
    }

    for (const assertion of assertions) {
      const key = buildAssertionKey(assertion);
      const status = assertion.status;
      const disabled = isDisabledStatus(status);
      const name = assertion.title || assertion.fullName || key;
      const tags = Array.isArray(assertion.tags) ? assertion.tags : [];
      this._recordCase(key, name, relPath, tags, disabled);

      const invocations = Number.isInteger(assertion.invocations) && assertion.invocations > 0
        ? assertion.invocations
        : 1;
      const retryReasonsCount = Array.isArray(assertion.retryReasons) ? assertion.retryReasons.length : 0;
      const durationMs = typeof assertion.duration === 'number' && Number.isFinite(assertion.duration) && assertion.duration >= 0
        ? assertion.duration
        : null;

      if (status === 'passed') {
        const retried = invocations > 1 || retryReasonsCount > 0;
        const attempts = retried ? Math.max(2, invocations, retryReasonsCount + 1) : 1;
        this._recordAttempt(key, {
          outcome: 'PASS',
          flaky: retried,
          attempts,
          durationMs,
          message: retried ? extractRetryMessage(assertion) : null
        });
      } else if (status === 'failed') {
        const outcome = classifyFailureOutcome(assertion);
        const message = Array.isArray(assertion.failureMessages) && assertion.failureMessages.length > 0
          ? assertion.failureMessages[0]
          : null;
        this._recordAttempt(key, {
          outcome,
          flaky: false,
          attempts: Math.max(1, invocations, retryReasonsCount + 1),
          durationMs,
          message
        });
      } else {
        this._recordAttempt(key, {
          outcome: 'SKIP',
          flaky: false,
          attempts: 1,
          durationMs,
          message: disabled ? `disabled (${status})` : null
        });
      }
    }
  }

  onRunComplete() {
    if (!this._manifestOut && !this._resultsOut) {
      return;
    }
    const header = manifest.formatHeaderLine(this._toolName, this._toolVersion);
    if (this._manifestOut) {
      const lines = [header];
      for (const entry of this._cases.values()) {
        lines.push(manifest.formatCaseLine(entry));
      }
      manifest.writeNdjsonAtomically(this._manifestOut, lines);
    }
    if (this._resultsOut) {
      const lines = [header];
      for (const fold of this._folds.values()) {
        lines.push(manifest.formatResultLine(manifest.finalizeFold(fold)));
      }
      manifest.writeNdjsonAtomically(this._resultsOut, lines);
    }
  }

  _recordCase(key, name, relPath, tags, disabled) {
    const existing = this._cases.get(key);
    if (!existing) {
      if (this._cases.size >= manifest.MAX_CASES) {
        throw new Error(`test case count exceeds limit ${manifest.MAX_CASES}`);
      }
      this._cases.set(key, {
        key,
        framework: this._framework,
        name,
        path: relPath,
        tags,
        disabled
      });
    } else if (disabled && !existing.disabled) {
      existing.disabled = true;
    }
  }

  _recordAttempt(key, attempt) {
    let fold = this._folds.get(key);
    if (!fold) {
      if (this._folds.size >= manifest.MAX_CASES) {
        throw new Error(`test result count exceeds limit ${manifest.MAX_CASES}`);
      }
      fold = manifest.createFold(key);
      this._folds.set(key, fold);
    }
    manifest.addAttemptToFold(fold, attempt);
  }
}

module.exports = VeridgerJestReporter;
