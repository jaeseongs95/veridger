// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');

const DEFAULT_TOOL = 'veridger-node-reporter';
const DEFAULT_FRAMEWORK = 'node-test';

function classifyNodeError(details) {
  const err = details && details.error ? details.error : null;
  if (!err) {
    return { outcome: 'FAIL', message: null };
  }
  const cause = err.cause && typeof err.cause === 'object' ? err.cause : err;
  const name = String(cause.name || err.name || '');
  const code = String(cause.code || err.code || '');
  const msg = typeof cause.message === 'string' && cause.message.trim().length > 0
    ? cause.message
    : (typeof err.message === 'string' ? err.message : String(err));
  if (code === 'ERR_ASSERTION' || name === 'AssertionError') {
    return { outcome: 'FAIL', message: msg };
  }
  if (name === 'ReferenceError' || name === 'TypeError' || name === 'SyntaxError' || name === 'RangeError') {
    return { outcome: 'ERROR', message: msg };
  }
  return { outcome: 'FAIL', message: msg };
}

/**
 * Processes an iterable of Node.js `node:test` reporter events into Veridger manifest cases and folded results.
 * Leaf tests emit cases and results; parent suites contribute only their title to nested leaf test keys.
 */
function collectNodeTestEvents(events, options) {
  const opts = options || {};
  const projectRoot = opts.projectRoot || process.env.VERIDGER_PROJECT_ROOT || process.cwd();
  const framework = manifest.sanitizeFramework(opts.framework || process.env.VERIDGER_FRAMEWORK || DEFAULT_FRAMEWORK);
  const cases = new Map();
  const folds = new Map();
  const stacksByFile = new Map();

  for (const event of events) {
    if (!event || !event.data) {
      continue;
    }
    const data = event.data;
    const nesting = Number.isInteger(data.nesting) && data.nesting >= 0 ? data.nesting : 0;
    const fileKey = typeof data.file === 'string' && data.file.length > 0 ? data.file : '<default>';
    let activeStack = stacksByFile.get(fileKey);
    if (!activeStack) {
      activeStack = [];
      stacksByFile.set(fileKey, activeStack);
    }

    if (event.type === 'test:start') {
      while (activeStack.length > nesting) {
        activeStack.pop();
      }
      if (activeStack.length > 0) {
        activeStack[activeStack.length - 1].hasChildren = true;
      }
      activeStack.push({
        name: typeof data.name === 'string' ? data.name.trim() : '',
        file: data.file || null,
        hasChildren: false
      });
      continue;
    }

    if (event.type === 'test:pass' || event.type === 'test:fail') {
      let frame = null;
      while (activeStack.length > nesting) {
        frame = activeStack.pop();
      }
      const isSuite = frame ? frame.hasChildren : false;
      const details = data.details || {};
      const isFileError = isSuite && event.type === 'test:fail' && nesting === 0 && !cases.size;
      if (isSuite && !isFileError) {
        continue;
      }
      const title = typeof data.name === 'string' && data.name.trim().length > 0
        ? data.name.trim()
        : (frame ? frame.name : 'unnamed');
      const ancestors = activeStack.map((f) => f.name).filter(Boolean);
      const fullName = [...ancestors, title].join(' ');
      const key = manifest.normalizeKey(fullName);
      const relPath = manifest.sanitizePath(data.file || (frame && frame.file), projectRoot);
      const skipped = Boolean(data.skip) || Boolean(data.todo);
      const durationMs = typeof details.duration_ms === 'number' && Number.isFinite(details.duration_ms) && details.duration_ms >= 0
        ? details.duration_ms
        : null;

      if (!cases.has(key)) {
        if (cases.size >= manifest.MAX_CASES) {
          throw new Error(`test case count exceeds limit ${manifest.MAX_CASES}`);
        }
        cases.set(key, {
          key,
          framework,
          name: title,
          path: relPath,
          tags: [],
          disabled: skipped
        });
      } else if (skipped) {
        cases.get(key).disabled = true;
      }

      let fold = folds.get(key);
      if (!fold) {
        fold = manifest.createFold(key);
        folds.set(key, fold);
      }

      if (skipped) {
        const reason = typeof data.skip === 'string' ? data.skip
          : (typeof data.todo === 'string' ? data.todo : (data.todo ? 'todo' : 'skipped'));
        manifest.addAttemptToFold(fold, {
          outcome: 'SKIP',
          flaky: false,
          attempts: 1,
          durationMs,
          message: reason
        });
      } else if (event.type === 'test:pass') {
        manifest.addAttemptToFold(fold, {
          outcome: 'PASS',
          flaky: false,
          attempts: 1,
          durationMs,
          message: null
        });
      } else {
        const errInfo = classifyNodeError(details);
        manifest.addAttemptToFold(fold, {
          outcome: errInfo.outcome,
          flaky: false,
          attempts: 1,
          durationMs,
          message: errInfo.message
        });
      }
    }
  }

  return {
    cases: Array.from(cases.values()),
    results: Array.from(folds.values()).map((fold) => manifest.finalizeFold(fold))
  };
}

/**
 * Custom Node.js test runner reporter (`node --test --test-reporter=./adapters/js/veridger-node-reporter.js`).
 * Dormant unless VERIDGER_MANIFEST_OUT or VERIDGER_RESULTS_OUT is configured. Zero network calls.
 */
async function* veridgerNodeReporter(source) {
  const manifestOut = process.env.VERIDGER_MANIFEST_OUT || null;
  const resultsOut = process.env.VERIDGER_RESULTS_OUT || null;
  const projectRoot = process.env.VERIDGER_PROJECT_ROOT || process.cwd();
  const framework = manifest.sanitizeFramework(process.env.VERIDGER_FRAMEWORK || DEFAULT_FRAMEWORK);
  const collected = [];
  for await (const event of source) {
    if (manifestOut || resultsOut) {
      collected.push(event);
    }
  }
  if (!manifestOut && !resultsOut) {
    return;
  }
  const { cases, results } = collectNodeTestEvents(collected, { projectRoot, framework });
  const header = manifest.formatHeaderLine(DEFAULT_TOOL, manifest.DEFAULT_TOOL_VERSION);
  if (manifestOut) {
    const lines = [header, ...cases.map((c) => manifest.formatCaseLine(c))];
    manifest.writeNdjsonAtomically(manifestOut, lines);
  }
  if (resultsOut) {
    const lines = [header, ...results.map((r) => manifest.formatResultLine(r))];
    manifest.writeNdjsonAtomically(resultsOut, lines);
  }
  yield '';
}

veridgerNodeReporter.collectNodeTestEvents = collectNodeTestEvents;

module.exports = veridgerNodeReporter;
