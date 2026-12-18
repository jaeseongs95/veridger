// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');
const discover = require('./veridger-js-discover.js');

const DEFAULT_TOOL = 'veridger-vitest-reporter';
const DEFAULT_FRAMEWORK = 'vitest';

function isDisabledMode(mode) {
  return mode === 'skip' || mode === 'todo';
}

function classifyVitestError(errors) {
  if (!Array.isArray(errors) || errors.length === 0) {
    return { outcome: 'FAIL', message: null };
  }
  const first = errors[0];
  const msg = first && typeof first.message === 'string' ? first.message : String(first);
  const name = first && typeof first.name === 'string' ? first.name : '';
  if (name === 'ReferenceError' || name === 'TypeError' || name === 'SyntaxError' || name === 'RangeError') {
    return { outcome: 'ERROR', message: msg };
  }
  if (/^(?:ReferenceError|TypeError|SyntaxError|RangeError):/.test(manifest.sanitizeMessage(msg) || '')) {
    return { outcome: 'ERROR', message: msg };
  }
  return { outcome: 'FAIL', message: msg };
}

function nonBlankString(value) {
  return typeof value === 'string' && value.trim().length > 0 ? value.trim() : null;
}

/**
 * Resolves a Vitest 3/4 TestCase's space-joined full name matching static discovery (`veridger-js-discover.js`),
 * CLI `tests-scan`, and the Vitest v2 task walker. Prefers walking the `parent` suite chain so `>` characters
 * inside suite or test titles are preserved verbatim; falls back to normalizing Vitest's ` > ` delimiter when
 * only `fullName` is supplied.
 */
function resolveVitest3FullName(testCase) {
  if (!testCase || typeof testCase !== 'object') {
    return '';
  }
  const ancestors = [];
  let cur = testCase.parent;
  let guard = 0;
  while (cur && typeof cur === 'object' && guard < 128) {
    guard++;
    if (cur.type === 'suite' && typeof cur.name === 'string' && cur.name.trim().length > 0) {
      ancestors.push(cur.name.trim());
    }
    cur = cur.parent;
  }
  if (ancestors.length > 0) {
    ancestors.reverse();
    const parts = [...ancestors];
    if (typeof testCase.name === 'string' && testCase.name.trim().length > 0) {
      parts.push(testCase.name.trim());
    }
    return parts.join(' ');
  }
  const rawFull = typeof testCase.fullName === 'string' ? testCase.fullName.trim() : '';
  const rawName = typeof testCase.name === 'string' ? testCase.name.trim() : '';
  if (rawFull && rawName && rawFull.endsWith(` > ${rawName}`)) {
    const prefix = rawFull.slice(0, rawFull.length - rawName.length - 3);
    const suiteParts = prefix.split(' > ').map((s) => s.trim()).filter(Boolean);
    return [...suiteParts, rawName].join(' ');
  }
  if (rawFull.includes(' > ')) {
    return rawFull.split(' > ').map((s) => s.trim()).filter(Boolean).join(' ');
  }
  return rawFull || rawName;
}

class VeridgerVitestReporter {
  constructor(options) {
    const opts = options || {};
    this._manifestOut = opts.manifestOut || process.env.VERIDGER_MANIFEST_OUT || null;
    this._resultsOut = opts.resultsOut || process.env.VERIDGER_RESULTS_OUT || null;
    this._projectRoot = opts.projectRoot || process.env.VERIDGER_PROJECT_ROOT || null;
    this._framework = manifest.sanitizeFramework(opts.framework || process.env.VERIDGER_FRAMEWORK || DEFAULT_FRAMEWORK);
    this._kinds = null;
    this._toolName = opts.toolName || DEFAULT_TOOL;
    this._toolVersion = opts.toolVersion || manifest.DEFAULT_TOOL_VERSION;
    this._cases = new Map();
    this._results = [];
    this._fileMetaCache = new Map();
    this._flushed = false;
  }

  onInit(ctx) {
    this._cases.clear();
    this._results = [];
    this._fileMetaCache.clear();
    this._flushed = false;
    if (!this._projectRoot && ctx && ctx.config && ctx.config.root) {
      this._projectRoot = ctx.config.root;
    }
    this._kinds = null;
  }

  /** The declared kind, else the one of veridger-test-kinds.txt at the project root, which is required. */
  _kindMap() {
    if (!this._kinds) {
      this._kinds = manifest.loadTestKindMap(this._projectRoot || process.cwd());
    }
    return this._kinds;
  }

  _getFileMeta(rawFile) {
    if (typeof rawFile !== 'string' || rawFile.length === 0) {
      return null;
    }
    let cached = this._fileMetaCache.get(rawFile);
    if (cached === undefined) {
      cached = discover.loadFileCaseMetadata(rawFile, {
        projectRoot: this._projectRoot || process.cwd(),
        framework: this._framework,
        kinds: this._kindMap()
      });
      this._fileMetaCache.set(rawFile, cached);
    }
    return cached;
  }

  /** Vitest v1/v2 completion hook. */
  onFinished(files) {
    if (this._flushed || (!this._manifestOut && !this._resultsOut)) {
      return;
    }
    this._cases.clear();
    this._results = [];
    const list = Array.isArray(files) ? files : [];
    for (const file of list) {
      this._collectV2File(file);
    }
    this._writeOutputs();
    this._flushed = true;
  }

  /** Vitest v3/v4 completion hook. */
  onTestRunEnd(testModules) {
    if (this._flushed || (!this._manifestOut && !this._resultsOut)) {
      return;
    }
    this._cases.clear();
    this._results = [];
    const modules = Array.isArray(testModules) ? testModules : [];
    for (const mod of modules) {
      this._collectTestModule(mod);
    }
    this._writeOutputs();
    this._flushed = true;
  }

  _recordHookOrModuleError(baseRef, relPath, errors, durationMs) {
    const normalizedBase = manifest.normalizeTestRef(baseRef);
    const testRef = this._cases.has(normalizedBase)
      ? manifest.normalizeTestRef(`${normalizedBase}#hook`)
      : normalizedBase;
    const fallbackTitle = relPath || testRef;
    this._recordCase({
      caseKind: this._kindMap().kindOf(relPath),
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
    const errInfo = classifyVitestError(errors);
    this._recordAttempt(testRef, {
      outcome: 'ERROR',
      flaky: false,
      attempts: 1,
      durationMs: typeof durationMs === 'number' && Number.isFinite(durationMs) && durationMs >= 0 ? durationMs : null,
      message: errInfo.message
    });
  }

  _collectV2File(file) {
    if (!file) {
      return;
    }
    const relPath = manifest.sanitizePath(file.filepath || file.name, this._projectRoot || process.cwd());
    const tasks = Array.isArray(file.tasks) ? file.tasks : [];
    const fileErrors = file.result && Array.isArray(file.result.errors) ? file.result.errors : [];
    if (tasks.length === 0) {
      if (fileErrors.length > 0 || (file.result && file.result.state === 'fail')) {
        this._recordHookOrModuleError(
          relPath || file.name || 'vitest-file-error',
          relPath,
          fileErrors,
          file.result ? file.result.duration : null
        );
      }
      return;
    }
    const fileMeta = this._getFileMeta(file.filepath || file.name);
    for (const task of tasks) {
      this._walkV2Task(task, [], relPath, isDisabledMode(file.mode), fileMeta);
    }
    if (fileErrors.length > 0) {
      this._recordHookOrModuleError(
        relPath || file.name || 'vitest-file-error',
        relPath,
        fileErrors,
        file.result ? file.result.duration : null
      );
    }
  }

  _walkV2Task(task, ancestors, relPath, inheritedDisabled, fileMeta) {
    if (!task) {
      return;
    }
    const disabled = inheritedDisabled || isDisabledMode(task.mode);
    if (task.type === 'suite') {
      const nextAncestors = [...ancestors, task.name];
      const children = Array.isArray(task.tasks) ? task.tasks : [];
      for (const child of children) {
        this._walkV2Task(child, nextAncestors, relPath, disabled, fileMeta);
      }
      const suiteErrors = task.result && Array.isArray(task.result.errors) ? task.result.errors : [];
      if (suiteErrors.length > 0) {
        const suiteRef = nextAncestors.filter(Boolean).join(' ') || relPath || 'vitest-suite-error';
        this._recordHookOrModuleError(
          suiteRef,
          relPath,
          suiteErrors,
          task.result ? task.result.duration : null
        );
      }
      return;
    }
    if (task.type !== 'test' && task.type !== 'custom') {
      return;
    }
    const fullName = [...ancestors, task.name].filter(Boolean).join(' ');
    const defaultRef = manifest.normalizeDerivedTestRef(fullName, relPath || 'vitest');
    const sdkMeta = fileMeta ? fileMeta.get(defaultRef) : null;
    const meta = (task.meta && typeof task.meta === 'object') ? task.meta : {};
    const vmeta = (meta.veridger && typeof meta.veridger === 'object') ? meta.veridger : meta;
    const caseKind = this._kindMap().resolve(nonBlankString(vmeta.kind) || (sdkMeta && sdkMeta.kind), relPath);
    const explicitRef = nonBlankString(vmeta.testRef) || (sdkMeta && sdkMeta.testRef);
    const testRef = explicitRef ? manifest.normalizeTestRef(explicitRef) : defaultRef;
    const title = nonBlankString(vmeta.title) || (sdkMeta && sdkMeta.title) || (task.name || fullName);
    const purpose = nonBlankString(vmeta.purpose) || (sdkMeta && sdkMeta.purpose) || title;
    const preconditions = nonBlankString(vmeta.preconditions) || (sdkMeta && sdkMeta.preconditions) || null;
    const steps = nonBlankString(vmeta.steps) || (sdkMeta && sdkMeta.steps) || null;
    const expectedResult = nonBlankString(vmeta.expectedResult) || (sdkMeta && sdkMeta.expectedResult) || null;
    const priority = nonBlankString(vmeta.priority) || (sdkMeta && sdkMeta.priority) || null;
    const metaTags = Array.isArray(vmeta.tags) ? vmeta.tags : (Array.isArray(meta.tags) ? meta.tags : []);
    const sdkTags = sdkMeta && Array.isArray(sdkMeta.tags) ? sdkMeta.tags : [];
    const tags = sdkTags.length > 0 ? manifest.normalizeTags([...metaTags, ...sdkTags]) : metaTags;
    this._recordCase({
      caseKind,
      testRef,
      title,
      purpose,
      preconditions,
      steps,
      expectedResult,
      priority,
      path: relPath,
      tags,
      disabled
    });

    const res = task.result || {};
    const state = res.state;
    const retryCount = Number.isInteger(res.retryCount) && res.retryCount > 0 ? res.retryCount : 0;
    const durationMs = typeof res.duration === 'number' && Number.isFinite(res.duration) && res.duration >= 0
      ? res.duration
      : null;

    if (state === 'pass') {
      const flaky = retryCount > 0;
      const errInfo = flaky ? classifyVitestError(res.errors) : { message: null };
      this._recordAttempt(testRef, {
        outcome: 'PASS',
        flaky,
        attempts: flaky ? retryCount + 1 : 1,
        durationMs,
        message: flaky ? errInfo.message : null
      });
    } else if (state === 'fail') {
      const errInfo = classifyVitestError(res.errors);
      this._recordAttempt(testRef, {
        outcome: errInfo.outcome,
        flaky: false,
        attempts: retryCount + 1,
        durationMs,
        message: errInfo.message
      });
    } else {
      this._recordAttempt(testRef, {
        outcome: 'SKIP',
        flaky: false,
        attempts: 1,
        durationMs,
        message: disabled ? `disabled (${task.mode || 'skip'})` : null
      });
    }
  }

  _collectTestModule(mod) {
    if (!mod) {
      return;
    }
    const relPath = manifest.sanitizePath(
      mod.relativeModuleId || mod.moduleId || (mod.task && mod.task.filepath),
      this._projectRoot || process.cwd()
    );
    const allTests = mod.children && typeof mod.children.allTests === 'function'
      ? Array.from(mod.children.allTests())
      : [];

    if (allTests.length === 0) {
      const errs = typeof mod.errors === 'function' ? mod.errors() : [];
      if (Array.isArray(errs) && errs.length > 0) {
        this._recordHookOrModuleError(relPath || 'vitest-module-error', relPath, errs, null);
      }
      return;
    }

    const fileMeta = this._getFileMeta(mod.moduleId || (mod.task && mod.task.filepath) || mod.relativeModuleId);
    for (const testCase of allTests) {
      const fullName = resolveVitest3FullName(testCase);
      const defaultRef = manifest.normalizeDerivedTestRef(fullName, relPath || 'vitest');
      const sdkMeta = fileMeta ? fileMeta.get(defaultRef) : null;
      const mode = (testCase.options && testCase.options.mode) || (testCase.task && testCase.task.mode);
      const disabled = isDisabledMode(mode);
      const meta = typeof testCase.meta === 'function' ? testCase.meta() : (testCase.meta || {});
      const vmeta = (meta && meta.veridger && typeof meta.veridger === 'object') ? meta.veridger : (meta || {});
      const caseKind = this._kindMap().resolve(nonBlankString(vmeta.kind) || (sdkMeta && sdkMeta.kind), relPath);
      const explicitRef = nonBlankString(vmeta.testRef) || (sdkMeta && sdkMeta.testRef);
      const testRef = explicitRef ? manifest.normalizeTestRef(explicitRef) : defaultRef;
      const title = nonBlankString(vmeta.title) || (sdkMeta && sdkMeta.title) || (testCase.name || fullName);
      const purpose = nonBlankString(vmeta.purpose) || (sdkMeta && sdkMeta.purpose) || title;
      const preconditions = nonBlankString(vmeta.preconditions) || (sdkMeta && sdkMeta.preconditions) || null;
      const steps = nonBlankString(vmeta.steps) || (sdkMeta && sdkMeta.steps) || null;
      const expectedResult = nonBlankString(vmeta.expectedResult) || (sdkMeta && sdkMeta.expectedResult) || null;
      const priority = nonBlankString(vmeta.priority) || (sdkMeta && sdkMeta.priority) || null;
      const metaTags = Array.isArray(vmeta.tags) ? vmeta.tags : (Array.isArray(meta && meta.tags) ? meta.tags : []);
      const sdkTags = sdkMeta && Array.isArray(sdkMeta.tags) ? sdkMeta.tags : [];
      const tags = sdkTags.length > 0 ? manifest.normalizeTags([...metaTags, ...sdkTags]) : metaTags;
      this._recordCase({
        caseKind,
        testRef,
        title,
        purpose,
        preconditions,
        steps,
        expectedResult,
        priority,
        path: relPath,
        tags,
        disabled
      });

      const res = typeof testCase.result === 'function' ? testCase.result() : (testCase.result || {});
      const diag = typeof testCase.diagnostic === 'function' ? (testCase.diagnostic() || {}) : {};
      const state = res.state;
      const retryCount = Number.isInteger(diag.retryCount) && diag.retryCount > 0 ? diag.retryCount : 0;
      const durationMs = typeof diag.duration === 'number' && Number.isFinite(diag.duration) && diag.duration >= 0
        ? diag.duration
        : null;

      if (state === 'passed' || state === 'pass') {
        const flaky = diag.flaky === true || retryCount > 0;
        const attempts = flaky ? Math.max(2, retryCount + 1) : 1;
        const errInfo = flaky ? classifyVitestError(res.errors) : { message: null };
        this._recordAttempt(testRef, {
          outcome: 'PASS',
          flaky,
          attempts,
          durationMs,
          message: flaky ? errInfo.message : null
        });
      } else if (state === 'failed' || state === 'fail') {
        const errInfo = classifyVitestError(res.errors);
        this._recordAttempt(testRef, {
          outcome: errInfo.outcome,
          flaky: false,
          attempts: Math.max(1, retryCount + 1),
          durationMs,
          message: errInfo.message
        });
      } else {
        this._recordAttempt(testRef, {
          outcome: 'SKIP',
          flaky: false,
          attempts: 1,
          durationMs,
          message: disabled ? `disabled (${mode || 'skip'})` : (res.note || null)
        });
      }
    }

    // Always record module-level and suite-level hook errors (beforeAll/afterAll) in Vitest v3/v4.
    const modErrors = typeof mod.errors === 'function' ? mod.errors() : [];
    if (Array.isArray(modErrors) && modErrors.length > 0) {
      this._recordHookOrModuleError(relPath || 'vitest-module-error', relPath, modErrors, null);
    }
    this._collectV3SuiteErrors(mod.children, relPath);
  }

  _collectV3SuiteErrors(collection, relPath) {
    if (!collection || typeof collection.allSuites !== 'function') {
      if (!collection || typeof collection.suites !== 'function') {
        return;
      }
      for (const suite of collection.suites()) {
        const sErrs = suite && typeof suite.errors === 'function' ? suite.errors() : [];
        if (Array.isArray(sErrs) && sErrs.length > 0) {
          this._recordHookOrModuleError(suite.fullName || suite.name || relPath || 'vitest-suite-error', relPath, sErrs, null);
        }
        if (suite && suite.children) {
          this._collectV3SuiteErrors(suite.children, relPath);
        }
      }
      return;
    }
    for (const suite of collection.allSuites()) {
      const sErrs = suite && typeof suite.errors === 'function' ? suite.errors() : [];
      if (Array.isArray(sErrs) && sErrs.length > 0) {
        this._recordHookOrModuleError(suite.fullName || suite.name || relPath || 'vitest-suite-error', relPath, sErrs, null);
      }
    }
  }

  _writeOutputs() {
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
    // Vitest already folds retries within each task/testCase (retryCount/flaky).
    // Never fold distinct tests sharing testRef into flaky PASS.
    if (this._results.length >= manifest.MAX_CASES) {
      throw new Error(`test result count exceeds limit ${manifest.MAX_CASES}`);
    }
    const fold = manifest.createFold(testRef);
    manifest.addAttemptToFold(fold, attempt);
    this._results.push(manifest.finalizeFold(fold));
  }
}

module.exports = VeridgerVitestReporter;
