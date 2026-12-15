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

class VeridgerVitestReporter {
  constructor(options) {
    const opts = options || {};
    this._manifestOut = opts.manifestOut || process.env.VERIDGER_MANIFEST_OUT || null;
    this._resultsOut = opts.resultsOut || process.env.VERIDGER_RESULTS_OUT || null;
    this._projectRoot = opts.projectRoot || process.env.VERIDGER_PROJECT_ROOT || null;
    this._framework = manifest.sanitizeFramework(opts.framework || process.env.VERIDGER_FRAMEWORK || DEFAULT_FRAMEWORK);
    this._toolName = opts.toolName || DEFAULT_TOOL;
    this._toolVersion = opts.toolVersion || manifest.DEFAULT_TOOL_VERSION;
    this._cases = new Map();
    this._folds = new Map();
    this._fileMetaCache = new Map();
    this._flushed = false;
  }

  onInit(ctx) {
    this._cases.clear();
    this._folds.clear();
    this._fileMetaCache.clear();
    this._flushed = false;
    if (!this._projectRoot && ctx && ctx.config && ctx.config.root) {
      this._projectRoot = ctx.config.root;
    }
  }

  _getFileMeta(rawFile) {
    if (typeof rawFile !== 'string' || rawFile.length === 0) {
      return null;
    }
    let cached = this._fileMetaCache.get(rawFile);
    if (cached === undefined) {
      cached = discover.loadFileCaseMetadata(rawFile, {
        projectRoot: this._projectRoot || process.cwd(),
        framework: this._framework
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
    this._folds.clear();
    const list = Array.isArray(files) ? files : [];
    for (const file of list) {
      this._collectLegacyFile(file);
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
    this._folds.clear();
    const modules = Array.isArray(testModules) ? testModules : [];
    for (const mod of modules) {
      this._collectTestModule(mod);
    }
    this._writeOutputs();
    this._flushed = true;
  }

  _collectLegacyFile(file) {
    if (!file) {
      return;
    }
    const relPath = manifest.sanitizePath(file.filepath || file.name, this._projectRoot || process.cwd());
    const tasks = Array.isArray(file.tasks) ? file.tasks : [];
    if (tasks.length === 0 && file.result && file.result.state === 'fail') {
      const key = manifest.normalizeKey(relPath || file.name || 'vitest-file-error');
      this._recordCase(key, relPath || key, relPath, [], false);
      const err = classifyVitestError(file.result.errors);
      this._recordAttempt(key, {
        outcome: 'ERROR',
        flaky: false,
        attempts: 1,
        durationMs: file.result.duration,
        message: err.message
      });
      return;
    }
    const fileMeta = this._getFileMeta(file.filepath || file.name);
    for (const task of tasks) {
      this._walkLegacyTask(task, [], relPath, isDisabledMode(file.mode), fileMeta);
    }
  }

  _walkLegacyTask(task, ancestors, relPath, inheritedDisabled, fileMeta) {
    if (!task) {
      return;
    }
    const disabled = inheritedDisabled || isDisabledMode(task.mode);
    if (task.type === 'suite') {
      const nextAncestors = [...ancestors, task.name];
      const children = Array.isArray(task.tasks) ? task.tasks : [];
      for (const child of children) {
        this._walkLegacyTask(child, nextAncestors, relPath, disabled, fileMeta);
      }
      return;
    }
    if (task.type !== 'test' && task.type !== 'custom') {
      return;
    }
    const fullName = [...ancestors, task.name].filter(Boolean).join(' ');
    const defaultKey = manifest.normalizeKey(fullName);
    const sdkMeta = fileMeta ? fileMeta.get(defaultKey) : null;
    const meta = (task.meta && typeof task.meta === 'object') ? task.meta : {};
    const vmeta = (meta.veridger && typeof meta.veridger === 'object') ? meta.veridger : meta;
    const explicitKey = typeof vmeta.key === 'string' && vmeta.key.trim().length > 0 ? vmeta.key : null;
    const explicitName = typeof vmeta.name === 'string' && vmeta.name.trim().length > 0 ? vmeta.name.trim() : null;
    const key = manifest.normalizeKey(explicitKey || (sdkMeta && sdkMeta.key) || fullName);
    const displayName = explicitName || (sdkMeta && sdkMeta.name) || (task.name || fullName);
    const metaTags = Array.isArray(vmeta.tags) ? vmeta.tags : (Array.isArray(meta.tags) ? meta.tags : []);
    const sdkTags = sdkMeta && Array.isArray(sdkMeta.tags) ? sdkMeta.tags : [];
    const tags = sdkTags.length > 0 ? manifest.normalizeTags([...metaTags, ...sdkTags]) : metaTags;
    this._recordCase(key, displayName, relPath, tags, disabled);

    const res = task.result || {};
    const state = res.state;
    const retryCount = Number.isInteger(res.retryCount) && res.retryCount > 0 ? res.retryCount : 0;
    const durationMs = typeof res.duration === 'number' && Number.isFinite(res.duration) && res.duration >= 0
      ? res.duration
      : null;

    if (state === 'pass') {
      const flaky = retryCount > 0;
      const errInfo = flaky ? classifyVitestError(res.errors) : { message: null };
      this._recordAttempt(key, {
        outcome: 'PASS',
        flaky,
        attempts: flaky ? retryCount + 1 : 1,
        durationMs,
        message: flaky ? errInfo.message : null
      });
    } else if (state === 'fail') {
      const errInfo = classifyVitestError(res.errors);
      this._recordAttempt(key, {
        outcome: errInfo.outcome,
        flaky: false,
        attempts: retryCount + 1,
        durationMs,
        message: errInfo.message
      });
    } else {
      this._recordAttempt(key, {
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
        const key = manifest.normalizeKey(relPath || 'vitest-module-error');
        this._recordCase(key, relPath || key, relPath, [], false);
        const errInfo = classifyVitestError(errs);
        this._recordAttempt(key, {
          outcome: 'ERROR',
          flaky: false,
          attempts: 1,
          durationMs: null,
          message: errInfo.message
        });
      }
      return;
    }

    const fileMeta = this._getFileMeta(mod.moduleId || (mod.task && mod.task.filepath) || mod.relativeModuleId);
    for (const testCase of allTests) {
      const fullName = testCase.fullName || testCase.name;
      const defaultKey = manifest.normalizeKey(fullName);
      const sdkMeta = fileMeta ? fileMeta.get(defaultKey) : null;
      const mode = (testCase.options && testCase.options.mode) || (testCase.task && testCase.task.mode);
      const disabled = isDisabledMode(mode);
      const meta = typeof testCase.meta === 'function' ? testCase.meta() : (testCase.meta || {});
      const vmeta = (meta && meta.veridger && typeof meta.veridger === 'object') ? meta.veridger : (meta || {});
      const explicitKey = typeof vmeta.key === 'string' && vmeta.key.trim().length > 0 ? vmeta.key : null;
      const explicitName = typeof vmeta.name === 'string' && vmeta.name.trim().length > 0 ? vmeta.name.trim() : null;
      const key = manifest.normalizeKey(explicitKey || (sdkMeta && sdkMeta.key) || fullName);
      const displayName = explicitName || (sdkMeta && sdkMeta.name) || (testCase.name || fullName);
      const metaTags = Array.isArray(vmeta.tags) ? vmeta.tags : (Array.isArray(meta && meta.tags) ? meta.tags : []);
      const sdkTags = sdkMeta && Array.isArray(sdkMeta.tags) ? sdkMeta.tags : [];
      const tags = sdkTags.length > 0 ? manifest.normalizeTags([...metaTags, ...sdkTags]) : metaTags;
      this._recordCase(key, displayName, relPath, tags, disabled);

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
        this._recordAttempt(key, {
          outcome: 'PASS',
          flaky,
          attempts,
          durationMs,
          message: flaky ? errInfo.message : null
        });
      } else if (state === 'failed' || state === 'fail') {
        const errInfo = classifyVitestError(res.errors);
        this._recordAttempt(key, {
          outcome: errInfo.outcome,
          flaky: false,
          attempts: Math.max(1, retryCount + 1),
          durationMs,
          message: errInfo.message
        });
      } else {
        this._recordAttempt(key, {
          outcome: 'SKIP',
          flaky: false,
          attempts: 1,
          durationMs,
          message: disabled ? `disabled (${mode || 'skip'})` : (res.note || null)
        });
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
    } else {
      if (disabled && !existing.disabled) {
        existing.disabled = true;
      }
      if (Array.isArray(tags) && tags.length > 0) {
        existing.tags = manifest.normalizeTags([...(existing.tags || []), ...tags]);
      }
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

module.exports = VeridgerVitestReporter;
