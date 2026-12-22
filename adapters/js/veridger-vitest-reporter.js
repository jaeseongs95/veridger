// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');
const discover = require('./veridger-js-discover.js');
const sdk = require('./veridger-sdk.js');

const DEFAULT_TOOL = 'veridger-vitest-reporter';
const DEFAULT_FRAMEWORK = 'vitest';
/** The test_ref of what fails in a run outside every file. */
const RUN_ERROR_REF = 'vitest-run-error';

function isDisabledMode(mode) {
  return mode === 'skip' || mode === 'todo';
}

function classifyVitestError(errors) {
  if (!Array.isArray(errors) || errors.length === 0) {
    // a failure that carries no error is no failed assertion: something stopped the test, as an error does
    return { outcome: 'ERROR', message: null };
  }
  const first = errors[0];
  const msg = manifest.errorText(first);
  const name = first && typeof first.name === 'string' ? first.name : '';
  if (name === 'ReferenceError' || name === 'TypeError' || name === 'SyntaxError' || name === 'RangeError') {
    return { outcome: 'ERROR', message: msg };
  }
  if (/^(?:ReferenceError|TypeError|SyntaxError|RangeError):/.test(manifest.sanitizeMessage(msg) || '')) {
    return { outcome: 'ERROR', message: msg };
  }
  return { outcome: 'FAIL', message: msg };
}

/**
 * Resolves the space-joined full name of a Vitest 3/4 TestCase or TestSuite as static discovery
 * (`veridger-js-discover.js`), CLI `tests-scan` and the Vitest v2 task walker write it: its name after the names of
 * the suites of its `parent` chain, which Vitest 3/4 always gives. `fullName` is never split, since a title may hold
 * the ` > ` that Vitest joins it with.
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
  ancestors.reverse();
  if (typeof testCase.name === 'string' && testCase.name.trim().length > 0) {
    ancestors.push(testCase.name.trim());
  }
  return ancestors.join(' ');
}

/**
 * What a test's meta declares of its case, checked and normalized by the rules of `veridgerCase`: its `veridger` object, else
 * the texts of the meta itself, whose other fields belong to the project. The tags of the meta count in both cases, as a list
 * or as one text.
 */
function veridgerMetaOf(meta) {
  const metaTags = manifest.normalizeTags(manifest.declaredTags(meta.tags));
  if (meta.veridger !== undefined) {
    const declared = sdk.normalizeMeta(meta.veridger, 'meta.veridger');
    return { ...declared, tags: [...declared.tags, ...metaTags] };
  }
  const texts = Object.entries(meta)
    .filter(([key, value]) => key !== 'tags' && sdk.ALLOWED_META_KEYS.has(key) && typeof value === 'string');
  return { ...sdk.normalizeMeta(Object.fromEntries(texts), 'meta'), tags: metaTags };
}

function v2ErrorsOf(task) {
  return task.result && Array.isArray(task.result.errors) ? task.result.errors : [];
}

/** True when something under this v2 task failed, which is reported there and explains the failed state of the task. */
function hasFailureBelow(task) {
  const children = task && Array.isArray(task.tasks) ? task.tasks : [];
  return children.some((child) => Boolean(child) && ((child.result && child.result.state === 'fail')
    || (child.type === 'suite' && (v2ErrorsOf(child).length > 0 || hasFailureBelow(child)))));
}

/** Every suite below a `TestCollection` of Vitest 3/4, at any depth. */
function* suitesBelow(collection) {
  if (collection && typeof collection.allSuites === 'function') {
    yield* collection.allSuites();
  } else if (collection && typeof collection.suites === 'function') {
    for (const suite of collection.suites()) {
      yield suite;
      yield* suitesBelow(suite.children);
    }
  }
}

function testsBelow(collection) {
  return collection && typeof collection.allTests === 'function' ? Array.from(collection.allTests()) : [];
}

function v3ErrorsOf(entity) {
  const errors = typeof entity.errors === 'function' ? entity.errors() : [];
  return Array.isArray(errors) ? errors : [];
}

function v3Failed(entity) {
  return v3ErrorsOf(entity).length > 0 || (typeof entity.state === 'function' && entity.state() === 'failed');
}

/** @returns {VitestTestResult} */
function v3ResultOf(testCase) {
  return (typeof testCase.result === 'function' ? testCase.result() : testCase.result) || {};
}

/**
 * Whether a module or a suite of Vitest 3/4 failed in a way that nothing below it reports: it has errors of its own (a hook,
 * the code outside the tests), or its state is failed while no test and no suite in it failed.
 */
function failedItself(entity) {
  if (v3ErrorsOf(entity).length > 0) {
    return true;
  }
  return v3Failed(entity)
    && !testsBelow(entity.children).some((testCase) => ['failed', 'fail'].includes(v3ResultOf(testCase).state))
    && !Array.from(suitesBelow(entity.children)).some(v3Failed);
}

/**
 * The part of a Vitest 3/4 `TestModule` that this reporter reads (`relativeModuleId` exists from Vitest 4 on).
 * @typedef {object} VitestTestModule
 * @property {string} [moduleId]
 * @property {string} [relativeModuleId]
 * @property {{ filepath?: string }} [task] the runner file task behind the module
 * @property {{ allTests?: () => Iterable<object> }} [children]
 * @property {() => unknown[]} [errors]
 * @property {() => string} [state] `passed`, `failed`, `skipped`, `pending` or `queued`
 */

/**
 * The part of a Vitest 3/4 `TestResult` that this reporter reads.
 * @typedef {object} VitestTestResult
 * @property {string} [state] `passed`, `failed`, `skipped` or `pending`
 * @property {unknown[]} [errors]
 * @property {string} [note] the reason given to a skipped test
 */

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

  /** Vitest v1/v2 completion hook; `errors` are the errors that belong to no file (an unhandled rejection). */
  onFinished(files, errors) {
    if (this._flushed || (!this._manifestOut && !this._resultsOut)) {
      return;
    }
    this._cases.clear();
    this._results = [];
    const list = Array.isArray(files) ? files : [];
    for (const file of list) {
      this._collectV2File(file);
    }
    this._recordRunErrors(errors, null);
    this._writeOutputs();
    this._flushed = true;
  }

  /**
   * Vitest v3/v4 completion hook. `reason` comes from the modules alone, so a run with unhandled errors may end as `passed`
   * though Vitest itself exits with a failure.
   */
  onTestRunEnd(testModules, unhandledErrors, reason) {
    if (this._flushed || (!this._manifestOut && !this._resultsOut)) {
      return;
    }
    this._cases.clear();
    this._results = [];
    const modules = Array.isArray(testModules) ? testModules : [];
    for (const mod of modules) {
      this._collectTestModule(mod);
    }
    this._recordRunErrors(unhandledErrors, reason);
    this._writeOutputs();
    this._flushed = true;
  }

  /** Records the errors of the run that belong to no test, and a failed run in which nothing failed, as one ERROR. */
  _recordRunErrors(errors, reason) {
    const list = Array.isArray(errors) ? errors : [];
    const isUnexplained = reason === 'failed' && !this._results.some((r) => r.outcome === 'FAIL' || r.outcome === 'ERROR');
    if (list.length > 0 || isUnexplained) {
      this._recordHookOrModuleError(RUN_ERROR_REF, null, list, null);
    }
  }

  _recordHookOrModuleError(baseRef, relPath, errors, durationMs) {
    const normalizedBase = manifest.normalizeDerivedTestRef(baseRef, relPath || 'vitest');
    const testRef = this._cases.has(normalizedBase)
      ? manifest.hookTestRef(normalizedBase, relPath || 'vitest')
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
    const message = errInfo.message || 'failed without an error (a hook, the setup or the module itself)';
    this._recordAttempt(testRef, {
      outcome: 'ERROR',
      flaky: false,
      attempts: 1,
      durationMs: typeof durationMs === 'number' && Number.isFinite(durationMs) && durationMs >= 0 ? durationMs : null,
      message
    });
  }

  _collectV2File(file) {
    if (!file) {
      return;
    }
    const relPath = manifest.sanitizePath(file.filepath || file.name, this._projectRoot || process.cwd());
    const tasks = Array.isArray(file.tasks) ? file.tasks : [];
    const fileErrors = v2ErrorsOf(file);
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
    // a failed file whose tests all passed failed in a hook or outside any test, and says so even with no error
    if (fileErrors.length > 0 || (file.result && file.result.state === 'fail' && !hasFailureBelow(file))) {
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
      const suiteErrors = v2ErrorsOf(task);
      if (suiteErrors.length > 0 || (task.result && task.result.state === 'fail' && !hasFailureBelow(task))) {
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
    const testRef = this._recordCaseOf(task.meta, sdkMeta, { relPath, defaultRef, name: task.name || fullName, disabled });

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

  /** @param {VitestTestModule | null | undefined} mod */
  _collectTestModule(mod) {
    if (!mod) {
      return;
    }
    const relPath = manifest.sanitizePath(
      mod.relativeModuleId || mod.moduleId || (mod.task && mod.task.filepath),
      this._projectRoot || process.cwd()
    );
    const fileMeta = this._getFileMeta(mod.moduleId || (mod.task && mod.task.filepath) || mod.relativeModuleId);
    for (const testCase of testsBelow(mod.children)) {
      const fullName = resolveVitest3FullName(testCase);
      const defaultRef = manifest.normalizeDerivedTestRef(fullName, relPath || 'vitest');
      const sdkMeta = fileMeta ? fileMeta.get(defaultRef) : null;
      const mode = (testCase.options && testCase.options.mode) || (testCase.task && testCase.task.mode);
      const disabled = isDisabledMode(mode);
      const meta = typeof testCase.meta === 'function' ? testCase.meta() : testCase.meta;
      const testRef = this._recordCaseOf(meta, sdkMeta, {
        relPath, defaultRef, name: testCase.name || fullName, disabled
      });

      const res = v3ResultOf(testCase);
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

    // a failure of the module or of a suite in a hook (`beforeAll`/`afterAll`) or outside any test is always recorded
    if (failedItself(mod)) {
      this._recordHookOrModuleError(relPath || 'vitest-module-error', relPath, v3ErrorsOf(mod), null);
    }
    for (const suite of suitesBelow(mod.children)) {
      if (failedItself(suite)) {
        this._recordHookOrModuleError(resolveVitest3FullName(suite) || relPath || 'vitest-suite-error', relPath,
          v3ErrorsOf(suite), null);
      }
    }
  }

  _writeOutputs() {
    manifest.writeOutputs({
      toolName: this._toolName,
      toolVersion: this._toolVersion,
      manifestOut: this._manifestOut,
      resultsOut: this._resultsOut,
      cases: this._cases,
      results: this._results
    });
  }

  /** Records the case of a test from its Vitest meta and the veridgerCase metadata of its source; returns its test_ref. */
  _recordCaseOf(meta, sdkMeta, { relPath, defaultRef, name, disabled }) {
    const declared = veridgerMetaOf(meta && typeof meta === 'object' ? meta : {});
    const caseKind = this._kindMap().resolve(declared.kind || (sdkMeta && sdkMeta.kind), relPath);
    const testRef = declared.testRef || (sdkMeta && sdkMeta.testRef) || defaultRef;
    const title = declared.title || (sdkMeta && sdkMeta.title) || name;
    const purpose = declared.purpose || (sdkMeta && sdkMeta.purpose) || title;
    this._recordCase({
      caseKind,
      testRef,
      title,
      purpose,
      preconditions: declared.preconditions || (sdkMeta && sdkMeta.preconditions) || null,
      steps: declared.steps || (sdkMeta && sdkMeta.steps) || null,
      expectedResult: declared.expectedResult || (sdkMeta && sdkMeta.expectedResult) || null,
      priority: declared.priority || (sdkMeta && sdkMeta.priority) || null,
      path: relPath,
      // the tags of the meta, of its veridger object and of the source all name the case
      tags: manifest.normalizeTags([...declared.tags, ...((sdkMeta && sdkMeta.tags) || [])]),
      disabled
    });
    return testRef;
  }

  _recordCase(entry) {
    manifest.recordCase(this._cases, entry, this._framework);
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
