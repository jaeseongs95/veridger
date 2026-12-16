// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const manifest = require('./veridger-manifest.js');
const discover = require('./veridger-js-discover.js');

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
  const failureType = String(err.failureType || '');
  const msg = typeof cause.message === 'string' && cause.message.trim().length > 0
    ? cause.message
    : (typeof err.message === 'string' ? err.message : String(err));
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

/**
 * Creates a streaming accumulator for Node.js `node:test` reporter events.
 * Only tracks active nesting frames, discovered cases, and result folds — never buffers raw event streams.
 */
function createNodeTestCollector(options) {
  const opts = options || {};
  const projectRoot = opts.projectRoot || process.env.VERIDGER_PROJECT_ROOT || process.cwd();
  const framework = manifest.sanitizeFramework(opts.framework || process.env.VERIDGER_FRAMEWORK || DEFAULT_FRAMEWORK);
  const defaultKind = manifest.normalizeCaseKind(
    opts.defaultKind || process.env.VERIDGER_DEFAULT_KIND || manifest.DEFAULT_CASE_KIND
  );
  const cases = new Map();
  const results = [];
  const stacksByFile = new Map();
  const fileMetaCache = new Map();

  function getFileMeta(rawFile) {
    if (typeof rawFile !== 'string' || rawFile.length === 0) {
      return null;
    }
    let cached = fileMetaCache.get(rawFile);
    if (cached === undefined) {
      cached = discover.loadFileCaseMetadata(rawFile, { projectRoot, framework, defaultKind });
      fileMetaCache.set(rawFile, cached);
    }
    return cached;
  }

  function processEvent(event) {
    if (!event || !event.data) {
      return;
    }
    const type = event.type;
    if (type !== 'test:start' && type !== 'test:pass' && type !== 'test:fail') {
      return;
    }
    const data = event.data;
    const nesting = Number.isInteger(data.nesting) && data.nesting >= 0 ? data.nesting : 0;
    const fileKey = typeof data.file === 'string' && data.file.length > 0 ? data.file : '<default>';
    let activeStack = stacksByFile.get(fileKey);
    if (!activeStack) {
      activeStack = [];
      stacksByFile.set(fileKey, activeStack);
    }

    if (type === 'test:start') {
      while (activeStack.length > nesting) {
        activeStack.pop();
      }
      if (activeStack.length > 0) {
        activeStack[activeStack.length - 1].hasChildren = true;
      }
      activeStack.push({
        name: typeof data.name === 'string' ? data.name.trim() : '',
        file: data.file || null,
        hasChildren: false,
        hasFailedChild: false
      });
      return;
    }

    let frame = null;
    while (activeStack.length > nesting) {
      frame = activeStack.pop();
    }
    const isSuite = frame ? frame.hasChildren : false;
    const details = data.details || {};
    const failureType = details.error && typeof details.error === 'object' ? details.error.failureType : null;
    const isHookFailure = type === 'test:fail' && failureType === 'hookFailed';
    const hasFailedChild = frame ? frame.hasFailedChild : false;

    if (type === 'test:fail' && activeStack.length > 0) {
      activeStack[activeStack.length - 1].hasFailedChild = true;
    }

    if (isSuite) {
      // Skip passing suites and suites whose failure is solely a rollup of already-recorded failing child tests.
      // Never drop hook failures (after/before) or unexplained suite/file failures.
      if (type === 'test:pass') {
        return;
      }
      if (hasFailedChild && !isHookFailure) {
        return;
      }
    }

    const rawFile = data.file || (frame && frame.file) || null;
    const relPath = manifest.sanitizePath(rawFile, projectRoot);
    let rawTitle = typeof data.name === 'string' && data.name.trim().length > 0
      ? data.name.trim()
      : (frame && frame.name ? frame.name : 'unnamed');
    if (nesting === 0 && rawFile && rawTitle === rawFile && relPath) {
      rawTitle = relPath;
    }
    const ancestors = activeStack.map((f) => f.name).filter(Boolean);
    const defaultFullName = manifest.normalizeDerivedTestRef([...ancestors, rawTitle].join(' '), relPath || 'node:test');
    const fileMeta = getFileMeta(rawFile);
    const sdkMeta = fileMeta ? fileMeta.get(defaultFullName) : null;
    const testRef = sdkMeta && sdkMeta.testRef ? sdkMeta.testRef : defaultFullName;
    const caseKind = manifest.normalizeCaseKind((sdkMeta && sdkMeta.kind) || defaultKind);
    const title = (sdkMeta && sdkMeta.title) || rawTitle;
    const purpose = (sdkMeta && sdkMeta.purpose) || title;
    const tags = sdkMeta && Array.isArray(sdkMeta.tags) ? sdkMeta.tags : [];

    const skipped = Boolean(data.skip) || Boolean(data.todo);
    const durationMs = typeof details.duration_ms === 'number' && Number.isFinite(details.duration_ms) && details.duration_ms >= 0
      ? details.duration_ms
      : null;

    if (!cases.has(testRef)) {
      if (cases.size >= manifest.MAX_CASES) {
        throw new Error(`test case count exceeds limit ${manifest.MAX_CASES}`);
      }
      cases.set(testRef, {
        caseKind,
        testRef,
        title,
        purpose,
        preconditions: sdkMeta ? sdkMeta.preconditions : null,
        steps: sdkMeta ? sdkMeta.steps : null,
        expectedResult: sdkMeta ? sdkMeta.expectedResult : null,
        priority: sdkMeta ? sdkMeta.priority : null,
        framework,
        path: relPath,
        tags,
        disabled: skipped
      });
    } else {
      const existing = cases.get(testRef);
      if (skipped) {
        existing.disabled = true;
      }
      if (tags.length > 0) {
        existing.tags = manifest.normalizeTags([...existing.tags, ...tags]);
      }
    }

    // node:test has no retry mechanism: every completed test/hook is a distinct test execution.
    // Never fold distinct tests sharing test_ref into flaky PASS; emit each result so failures
    // are preserved and duplicate test_refs are caught by the server.
    if (results.length >= manifest.MAX_CASES) {
      throw new Error(`test result count exceeds limit ${manifest.MAX_CASES}`);
    }
    const fold = manifest.createFold(testRef);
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
    } else if (type === 'test:pass') {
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
    results.push(manifest.finalizeFold(fold));
  }

  function finalize() {
    return {
      cases: Array.from(cases.values()),
      results: results.slice()
    };
  }

  return { processEvent, finalize };
}

/**
 * Processes an iterable of Node.js `node:test` reporter events into Veridger manifest cases and folded results.
 * Leaf tests emit cases and results; parent suites contribute only their title to nested leaf test references,
 * while hook failures and unexplained suite/file failures are preserved as failures.
 */
function collectNodeTestEvents(events, options) {
  const collector = createNodeTestCollector(options);
  for (const event of events) {
    collector.processEvent(event);
  }
  return collector.finalize();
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
  const defaultKind = manifest.normalizeCaseKind(process.env.VERIDGER_DEFAULT_KIND || manifest.DEFAULT_CASE_KIND);
  const collector = (manifestOut || resultsOut)
    ? createNodeTestCollector({ projectRoot, framework, defaultKind })
    : null;

  for await (const event of source) {
    if (collector) {
      collector.processEvent(event);
    }
  }
  if (!collector) {
    return;
  }
  const { cases, results } = collector.finalize();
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

veridgerNodeReporter.createNodeTestCollector = createNodeTestCollector;
veridgerNodeReporter.collectNodeTestEvents = collectNodeTestEvents;

module.exports = veridgerNodeReporter;
