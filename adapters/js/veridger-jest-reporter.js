// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');
const discover = require('./veridger-js-discover.js');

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

function buildAssertionTestRef(assertionResult, contextLabel) {
  if (typeof assertionResult.fullName === 'string' && assertionResult.fullName.trim().length > 0) {
    return manifest.normalizeDerivedTestRef(assertionResult.fullName, contextLabel || 'jest');
  }
  const ancestors = Array.isArray(assertionResult.ancestorTitles) ? assertionResult.ancestorTitles : [];
  const parts = ancestors.filter((s) => typeof s === 'string' && s.trim().length > 0);
  if (typeof assertionResult.title === 'string' && assertionResult.title.trim().length > 0) {
    parts.push(assertionResult.title.trim());
  }
  return manifest.normalizeDerivedTestRef(parts.join(' '), contextLabel || 'jest');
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
    // The kind of a case is the declared one, else the one of veridger-test-kinds.txt at the project root, which a
    // reporter that writes anything requires.
    this._kinds = this._manifestOut || this._resultsOut ? manifest.loadTestKindMap(this._projectRoot) : null;
    this._toolName = opts.toolName || DEFAULT_TOOL;
    this._toolVersion = opts.toolVersion || manifest.DEFAULT_TOOL_VERSION;
    this._cases = new Map();
    this._results = [];
    this._fileMetaCache = new Map();
  }

  onRunStart() {
    this._cases.clear();
    this._results = [];
    this._fileMetaCache.clear();
  }

  _getFileMeta(rawFile) {
    if (typeof rawFile !== 'string' || rawFile.length === 0) {
      return null;
    }
    let cached = this._fileMetaCache.get(rawFile);
    if (cached === undefined) {
      cached = discover.loadFileCaseMetadata(rawFile, {
        projectRoot: this._projectRoot,
        framework: this._framework,
        kinds: this._kinds
      });
      this._fileMetaCache.set(rawFile, cached);
    }
    return cached;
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

    const fileMeta = assertions.length > 0 ? this._getFileMeta(testResult.testFilePath) : null;
    for (const assertion of assertions) {
      const defaultRef = buildAssertionTestRef(assertion, relPath);
      const sdkMeta = fileMeta ? fileMeta.get(defaultRef) : null;
      const testRef = sdkMeta && sdkMeta.testRef ? sdkMeta.testRef : defaultRef;
      const caseKind = this._kinds.resolve(sdkMeta && sdkMeta.kind, relPath);
      const status = assertion.status;
      const disabled = isDisabledStatus(status);
      const title = (sdkMeta && sdkMeta.title) || assertion.title || assertion.fullName || testRef;
      const purpose = (sdkMeta && sdkMeta.purpose) || title;
      const assertionTags = Array.isArray(assertion.tags) ? assertion.tags : [];
      const sdkTags = sdkMeta && Array.isArray(sdkMeta.tags) ? sdkMeta.tags : [];
      const tags = sdkTags.length > 0 ? manifest.normalizeTags([...assertionTags, ...sdkTags]) : assertionTags;
      this._recordCase({
        caseKind,
        testRef,
        title,
        purpose,
        preconditions: sdkMeta ? sdkMeta.preconditions : null,
        steps: sdkMeta ? sdkMeta.steps : null,
        expectedResult: sdkMeta ? sdkMeta.expectedResult : null,
        priority: sdkMeta ? sdkMeta.priority : null,
        path: relPath,
        tags,
        disabled
      });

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
        this._recordAttempt(testRef, {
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
        this._recordAttempt(testRef, {
          outcome,
          flaky: false,
          attempts: Math.max(1, invocations, retryReasonsCount + 1),
          durationMs,
          message
        });
      } else {
        this._recordAttempt(testRef, {
          outcome: 'SKIP',
          flaky: false,
          attempts: 1,
          durationMs,
          message: disabled ? `disabled (${status})` : null
        });
      }
    }

    // Always record file/suite-level hook or execution errors (e.g. afterAll/beforeAll throwing)
    // even when leaf assertions passed, so a failing Jest suite can never report 100% PASS.
    if (testResult.testExecError) {
      const baseRef = relPath || 'jest-file-error';
      const testRef = manifest.normalizeTestRef(this._cases.has(baseRef) ? `${baseRef}#hook` : baseRef);
      const fallbackTitle = relPath || testRef;
      this._recordCase({
        caseKind: this._kinds.kindOf(relPath),
        testRef,
        title: fallbackTitle,
        purpose: fallbackTitle,
        preconditions: null,
        steps: null,
        expectedResult: null,
        priority: null,
        path: relPath,
        tags: [],
        disabled: false
      });
      const errMsg = testResult.testExecError.message || String(testResult.testExecError);
      this._recordAttempt(testRef, {
        outcome: 'ERROR',
        flaky: false,
        attempts: 1,
        durationMs: null,
        message: errMsg
      });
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
      for (const res of manifest.combineResultsByRef(this._results)) {
        lines.push(manifest.formatResultLine(res));
      }
      manifest.writeNdjsonAtomically(this._resultsOut, lines);
    }
  }

  _recordCase(entry) {
    const existing = this._cases.get(entry.testRef);
    if (!existing) {
      if (this._cases.size >= manifest.MAX_CASES) {
        throw new Error(`test case count exceeds limit ${manifest.MAX_CASES}`);
      }
      this._cases.set(entry.testRef, {
        caseKind: entry.caseKind,
        testRef: entry.testRef,
        title: entry.title,
        purpose: entry.purpose,
        preconditions: entry.preconditions,
        steps: entry.steps,
        expectedResult: entry.expectedResult,
        priority: entry.priority,
        framework: this._framework,
        path: entry.path,
        tags: entry.tags,
        disabled: entry.disabled
      });
    } else {
      if (entry.disabled && !existing.disabled) {
        existing.disabled = true;
      }
      if (Array.isArray(entry.tags) && entry.tags.length > 0) {
        existing.tags = manifest.normalizeTags([...(existing.tags || []), ...entry.tags]);
      }
    }
  }

  _recordAttempt(testRef, attempt) {
    // Jest already folds retries within each assertion (invocations/retryReasons).
    // Never fold distinct assertions sharing testRef into flaky PASS.
    if (this._results.length >= manifest.MAX_CASES) {
      throw new Error(`test result count exceeds limit ${manifest.MAX_CASES}`);
    }
    const fold = manifest.createFold(testRef);
    manifest.addAttemptToFold(fold, attempt);
    this._results.push(manifest.finalizeFold(fold));
  }
}

module.exports = VeridgerJestReporter;
