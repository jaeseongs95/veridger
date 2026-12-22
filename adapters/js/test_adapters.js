// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const assert = require('node:assert');
const childProcess = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const url = require('node:url');
const util = require('node:util');

const manifest = require('./veridger-manifest.js');
const VeridgerJestReporter = require('./veridger-jest-reporter.js');
const VeridgerVitestReporter = require('./veridger-vitest-reporter.js');
const discover = require('./veridger-js-discover.js');
const sdk = require('./veridger-sdk.js');
const nodeReporter = require('./veridger-node-reporter.js');

const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'veridger-js-adapter-test-'));
let passed = 0;

// the version of the build (build.gradle.kts), which the release raises: the adapter and its SDK name the same one
const BUILD_VERSION = /^version = "([^"]+)"$/m.exec(
  fs.readFileSync(path.join(__dirname, '..', '..', 'build.gradle.kts'), 'utf8'))[1];

function test(name, fn) {
  fn();
  passed++;
  process.stdout.write(`PASS: ${name}\n`);
}

/** Runs action within limitMs of the processor time of this process, which other work of the machine does not use up. */
function withinCpuTime(what, limitMs, action) {
  const before = process.cpuUsage();
  const result = action();
  const used = process.cpuUsage(before);
  const usedMs = (used.user + used.system) / 1000;
  assert.ok(usedMs < limitMs, `${what} took ${usedMs} ms of processor time, the limit is ${limitMs} ms`);
  return result;
}

/** A project folder under the temporary root with a kind map (by default every path is UNIT). */
function kindRoot(name, mapText) {
  const dir = path.join(tmpRoot, name);
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(path.join(dir, manifest.TEST_KIND_MAP_FILE), mapText || '** = UNIT\n', 'utf8');
  return dir;
}

/**
 * Requires `action` to refuse every text of `refusals` with an error that its pattern matches.
 * @param {[string, RegExp][]} refusals
 * @param {(given: string) => unknown} action
 */
function assertRefusals(refusals, action) {
  for (const [given, expected] of refusals) {
    assert.throws(() => action(given), expected, JSON.stringify(given));
  }
}

function readNdjson(filePath) {
  const raw = fs.readFileSync(filePath, 'utf8');
  assert.strictEqual(raw.endsWith('\n'), true, 'NDJSON must end with LF');
  assert.strictEqual(raw.includes('\r\n'), false, 'NDJSON must use LF only');
  return raw.trim().split('\n').map((line) => JSON.parse(line));
}

/** Links `link` to the folder `target`: a symbolic link, or a junction where the user may make no symbolic link. */
function linkFolder(target, link) {
  try {
    fs.symlinkSync(target, link, 'dir');
  } catch (err) {
    if (!err || (err.code !== 'EPERM' && err.code !== 'EACCES' && err.code !== 'ENOTSUP')) {
      throw err;
    }
    fs.symlinkSync(target, link, 'junction');
  }
}

/** Runs `action` while fs[name] is `replacement(original)`; the original is back whatever happens. */
function withFs(name, replacement, action) {
  const original = fs[name];
  fs[name] = replacement(original);
  try {
    return action();
  } finally {
    fs[name] = original;
  }
}

/** The test_refs that static discovery finds in one source file of its own project. */
function refsOfSource(name, source, framework = 'jest', fileName = 'probe.test.ts') {
  const projectRoot = kindRoot(name);
  const file = path.join(projectRoot, 'src', fileName);
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, source, 'utf8');
  return discover.discoverFiles([file], { projectRoot, framework });
}

/**
 * The children of a Vitest 3/4 module or suite as a `TestCollection`: generator methods over the direct children
 * (`tests`, `suites`) and over every level below (`allTests`, `allSuites`), with an optional state filter.
 */
function vitestCollection(items) {
  return {
    size: items.length,
    *[Symbol.iterator]() {
      yield* items;
    },
    *tests(state) {
      for (const item of items) {
        if (item.type === 'test' && (!state || item.result().state === state)) {
          yield item;
        }
      }
    },
    *suites() {
      for (const item of items) {
        if (item.type === 'suite') {
          yield item;
        }
      }
    },
    *allTests(state) {
      for (const item of items) {
        if (item.type === 'suite') {
          yield* item.children.allTests(state);
        } else if (!state || item.result().state === state) {
          yield item;
        }
      }
    },
    *allSuites() {
      for (const item of items) {
        if (item.type === 'suite') {
          yield item;
          yield* item.children.allSuites();
        }
      }
    }
  };
}

function vitestChildren(specs, parent, mod) {
  return specs.map((spec) => {
    const name = spec.suite !== undefined ? spec.suite : spec.test;
    const fullName = parent.type === 'module' ? name : `${parent.fullName} > ${name}`;
    const options = { mode: spec.mode || 'run', each: Boolean(spec.each), concurrent: false, shuffle: false, retry: 0, repeats: 0 };
    if (spec.suite !== undefined) {
      const suite = {
        type: 'suite', name, fullName, parent, module: mod, options, errors: () => spec.errors || [], state: () => spec.state || 'passed'
      };
      suite.children = vitestCollection(vitestChildren(spec.children || [], suite, mod));
      return suite;
    }
    const ran = spec.state !== 'skipped' && spec.state !== 'pending';
    return {
      type: 'test',
      name,
      fullName,
      parent,
      module: mod,
      options,
      meta: () => spec.meta || {},
      result: () => (spec.state === 'skipped'
        ? { state: 'skipped', note: spec.note, errors: undefined }
        : { state: spec.state, errors: spec.errors }),
      // Vitest gives no diagnostic for a test that did not run
      diagnostic: () => (ran
        ? { slow: false, heap: undefined, duration: spec.duration || 1, startTime: 0, retryCount: spec.retryCount || 0,
          repeatCount: 0, flaky: spec.retryCount > 0 }
        : undefined)
    };
  });
}

/**
 * A test module as Vitest 3 and 4 hand it to `onTestRunEnd`: TestModule, TestSuite and TestCase objects linked both ways
 * (`parent`, `module`), whose children are TestCollections, with `result()`, `diagnostic()`, `meta()` and `errors()`
 * methods and a `fullName` joined with ' > '. Only Vitest 4 gives `relativeModuleId`.
 */
function vitestModule({ moduleId, relativeModuleId, errors, state, children }) {
  const mod = {
    type: 'module', moduleId, errors: () => errors || [], state: () => state || 'passed', diagnostic: () => ({ duration: 1 })
  };
  mod.module = mod;
  if (relativeModuleId !== undefined) {
    mod.relativeModuleId = relativeModuleId;
  }
  mod.children = vitestCollection(vitestChildren(children, mod, mod));
  return mod;
}

/** Loads a test file whose runner gives `describe`, `test` and `it` as globals; answers the tests it declares, one per row. */
function runWithGlobals(file) {
  const found = [];
  const suites = [];
  const declare = (title) => found.push({ suites: [...suites], title });
  declare.each = (rows) => (title) => rows.forEach((row) => declare(util.format(title, row)));
  const globals = {
    test: declare,
    it: declare,
    describe: (title, body) => {
      suites.push(title);
      body();
      suites.pop();
    }
  };
  Object.assign(globalThis, globals);
  try {
    require(file);
  } finally {
    Object.keys(globals).forEach((name) => delete globalThis[name]);
  }
  return found;
}

try {
  test('manifest normalizes NFC, enforces 512 bytes, rejects control/bidi chars and ledger IDs', () => {
    assert.strictEqual(manifest.FORMAT_VERSION, 2);
    assert.strictEqual(manifest.DEFAULT_TOOL_VERSION, BUILD_VERSION);
    assert.strictEqual(manifest.normalizeTestRef('  cafe\u0301 totals  '), 'caf\u00e9 totals');
    assert.strictEqual(manifest.normalizeTestRef('a'.repeat(512)).length, 512);
    assert.throws(() => manifest.normalizeTestRef('a'.repeat(513)));
    assert.throws(() => manifest.normalizeTestRef('\u00e9'.repeat(257)));
    assert.throws(() => manifest.normalizeTestRef('   '));
    assert.throws(() => manifest.normalizeTestRef('bad\u202ebidi'));
    assert.throws(() => manifest.normalizeTestRef('Cart ACME-T-0001 works'));
    assert.throws(() => manifest.normalizeTestRef('Cart ACME-TC-UNIT-0001 works'));
    assert.throws(() => manifest.normalizeTestRef('Cart ACME-TC-0001 works'));
    assert.throws(() => manifest.normalizeTags(['ACME-TC-SEC-0002']));
    assert.throws(() => manifest.normalizeTags(['api', null]), /tags is required/);
    assert.throws(() => manifest.normalizeTags(['api', '']), /tags must not be blank/);
    assert.throws(() => manifest.normalizeTags(['api', '   ']), /tags must not be blank/);
    assert.strictEqual(
      manifest.maskLedgerIds('see ACME-I-0042, STUDIO-ADR-0001, ACME-TC-E2E-0005'),
      'see [id], [id], [id]'
    );
    assert.strictEqual(
      manifest.sanitizeMessage('\n\u001B[31mError: expected 3 for ACME-TC-UNIT-0001\u001B[0m\n  at cart.test.ts:9'),
      'Error: expected 3 for [id]'
    );
    const longEmoji = '\uD83D\uDE00'.repeat(2010);
    assert.strictEqual(Array.from(manifest.sanitizeMessage(longEmoji)).length, 2000);

    // case_kind and priority validation
    assert.throws(() => manifest.normalizeCaseKind(null), /case_kind is required/);
    assert.throws(() => manifest.normalizeCaseKind('  '), /case_kind is required/);
    assert.strictEqual(manifest.normalizeCaseKind(' IT_DB '), 'IT_DB');
    assert.throws(() => manifest.normalizeCaseKind('unit'));
    assert.strictEqual(manifest.normalizePriority(null), null);
    assert.strictEqual(manifest.normalizePriority('P1'), 'P1');
    assert.throws(() => manifest.normalizePriority('P4'));

    // QA prose preserves ledger IDs while stripping control/Bidi chars
    assert.strictEqual(
      manifest.sanitizeQaSingleLine('Check ACME-S-0001\nand\tACME-TC-UNIT-0002\u202E', 300),
      'Check ACME-S-0001 and ACME-TC-UNIT-0002'
    );
    assert.strictEqual(
      manifest.sanitizeQaMultiLine('Line 1 ACME-I-0007\r\n\tLine 2\u202E', 2000),
      'Line 1 ACME-I-0007\n\tLine 2'
    );
  });

  test('safe atomic writer rejects UNC, mixed-slash UNC, reserved device names, and directory junctions/symlinks', () => {
    assert.throws(() => manifest.validateOutputPath(''));
    assert.throws(() => manifest.validateOutputPath('\\\\host\\share\\out.ndjson'));
    assert.throws(() => manifest.validateOutputPath('\\/host/share/out.ndjson'));
    assert.throws(() => manifest.validateOutputPath('/\\host/share/out.ndjson'));
    assert.throws(() => manifest.validateOutputPath('//host/share/out.ndjson'));
    assert.throws(() => manifest.validateOutputPath('\\\\?\\C:\\out.ndjson'));
    assert.throws(() => manifest.validateOutputPath('C:rel.ndjson'));
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'NUL')));
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'NUL .ndjson')));
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'CON .txt')));
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'LPT1.')));
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'COM1.ndjson')));
    for (const name of ['CONIN$', 'conout$.ndjson', 'COM0', 'lpt0.txt', 'COM\u00B9.ndjson', 'LPT\u00B3', 'NUL:stream',
      'out.ndjson:hidden', 'out.ndjson:$DATA', path.join('dir:stream', 'out.ndjson')]) {
      assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, name)), undefined, name);
    }
    for (const prefixed of ['\\??\\C:\\out.ndjson', '/??/UNC/host/share/out.ndjson']) {
      assert.throws(() => manifest.validateOutputPath(prefixed), /UNC and device/, prefixed);
    }
    assert.strictEqual(path.basename(manifest.validateOutputPath(path.join(tmpRoot, 'COM10.ndjson'))), 'COM10.ndjson');
    assert.strictEqual(path.basename(manifest.validateOutputPath(path.join(tmpRoot, 'CONINx.ndjson'))), 'CONINx.ndjson');

    // a file read is the file looked at: a link, a folder and a file over the limit are refused, a missing file is ENOENT
    const plainFile = path.join(tmpRoot, 'plain.txt');
    fs.writeFileSync(plainFile, 'abc', 'utf8');
    assert.strictEqual(new TextDecoder().decode(manifest.readPlainFileSync(plainFile, 3)), 'abc');
    assert.throws(() => manifest.readPlainFileSync(plainFile, 2), /larger than 2 bytes/);
    assert.throws(() => manifest.readPlainFileSync(tmpRoot, 10), /not a regular file/);
    assert.throws(() => manifest.readPlainFileSync(path.join(tmpRoot, 'missing.txt'), 10), (err) => err.code === 'ENOENT');

    const realDir = path.join(tmpRoot, 'real-dir');
    const nestedReal = path.join(realDir, 'sub');
    fs.mkdirSync(nestedReal, { recursive: true });
    fs.writeFileSync(path.join(nestedReal, 'secret.test.js'), "test('leaked', () => {});\n", 'utf8');
    const linkDir = path.join(tmpRoot, 'junction-dir');
    linkFolder(realDir, linkDir);
    assert.throws(() => {
      manifest.writeNdjsonAtomically(path.join(linkDir, 'escape.ndjson'), [
        manifest.formatHeaderLine('test', manifest.DEFAULT_TOOL_VERSION)
      ]);
    });
    assert.throws(() => {
      manifest.writeNdjsonAtomically(path.join(linkDir, 'sub', 'escape.ndjson'), [
        manifest.formatHeaderLine('test', manifest.DEFAULT_TOOL_VERSION)
      ]);
    });
    assert.strictEqual(fs.existsSync(path.join(realDir, 'escape.ndjson')), false);
    assert.strictEqual(fs.existsSync(path.join(nestedReal, 'escape.ndjson')), false);
    // a parent-directory segment that steps back out of the link is refused, though the normalized path holds no link
    assert.throws(() => manifest.validateOutputPath(`${linkDir}${path.sep}..${path.sep}stepped.ndjson`), /step back out/);
    assert.strictEqual(manifest.validateOutputPath(path.join(tmpRoot, 'plain-out.ndjson')), path.join(tmpRoot, 'plain-out.ndjson'));

    // the metadata a reporter reads is refused with its reason, never silently dropped; only a missing file is empty
    assert.throws(() => discover.loadFileCaseMetadata(path.join(linkDir, 'sub', 'secret.test.js')), /symlink or junction/);
    assert.throws(() => discover.loadFileCaseMetadata(path.join(tmpRoot, 'CONIN$')), /reserved device name/);
    assert.throws(() => discover.loadFileCaseMetadata(nestedReal), /not a regular file/);
    assert.strictEqual(discover.loadFileCaseMetadata(path.join(tmpRoot, 'missing.test.js')).size, 0);

    // Discovery refuses direct and ancestor junctions/symlinks, drive-relative paths, and reserved names
    const inRoot = { projectRoot: kindRoot('refused-inputs') };
    assert.throws(() => discover.discoverFiles([linkDir], inRoot), /symlink or junction/);
    assert.throws(() => discover.discoverFiles([path.join(linkDir, 'sub')], inRoot), /symlink or junction/);
    assert.throws(() => discover.discoverFiles([path.join(linkDir, 'sub', 'secret.test.js')], inRoot), /symlink or junction/);
    assert.throws(() => discover.discoverFiles(['C:rel.test.js'], inRoot), /drive-relative/);
    assert.throws(() => discover.discoverFiles([path.join(tmpRoot, 'NUL .test.js')], inRoot), /reserved device name/);
    assert.throws(() => discover.runCli([
      `--out=${path.join(tmpRoot, 'ok-out.ndjson')}`,
      `--root=${path.join(linkDir, 'sub')}`,
      realDir
    ]), /symlink or junction/);
    assert.throws(() => discover.runCli([
      `--out=${path.join(tmpRoot, 'ok-out-root.ndjson')}`,
      `--root=${linkDir}`,
      realDir
    ]), /symlink or junction/);
    const listFile = path.join(nestedReal, 'files.txt');
    fs.writeFileSync(listFile, `${path.join(nestedReal, 'secret.test.js')}\n`, 'utf8');
    assert.throws(() => discover.runCli([
      `--out=${path.join(tmpRoot, 'ok-out2.ndjson')}`,
      `--files-from=${path.join(linkDir, 'sub', 'files.txt')}`
    ]), /symlink or junction/);
    assert.throws(() => manifest.validateOutputPath('dir:stream/../out.ndjson'), /alternate data streams/);
    assert.throws(() => manifest.validateOutputPath(`${tmpRoot}${path.sep}dir:stream${path.sep}..${path.sep}out.ndjson`), /alternate data streams/);
    const invalidUtf8List = path.join(tmpRoot, 'invalid-files.txt');
    fs.writeFileSync(invalidUtf8List, Buffer.from([0x61, 0xff, 0x0a]));
    assert.throws(() => discover.runCli([
      `--out=${path.join(tmpRoot, 'bad-utf8-list.ndjson')}`,
      `--files-from=${invalidUtf8List}`
    ]), /invalid --files-from path/);
    const invalidUtf8Source = path.join(tmpRoot, 'bad-utf8.test.js');
    fs.writeFileSync(invalidUtf8Source, Buffer.from([0x61, 0xff]));
    assert.throws(() => discover.discoverFiles([invalidUtf8Source], { projectRoot: kindRoot('bad-utf8-src'), framework: 'jest' }));
  });

  test('safe atomic writer preserves primary error when cleanup unlinkSync fails after a failed write', () => {
    const outPath = path.join(tmpRoot, 'cleanup-mask', 'results.ndjson');
    const origRename = fs.renameSync;
    const origUnlink = fs.unlinkSync;
    const leftoverTemps = [];
    const primaryErr = new Error('primary-rename-failure');
    const cleanupErr = Object.assign(new Error('cleanup-ebusy'), { code: 'EBUSY' });
    fs.renameSync = () => {
      throw primaryErr;
    };
    fs.unlinkSync = (p) => {
      leftoverTemps.push(p);
      throw cleanupErr;
    };
    try {
      assert.throws(
        () => manifest.writeNdjsonAtomically(outPath, [manifest.formatHeaderLine('test')]),
        (thrown) => thrown === primaryErr && Array.isArray(thrown.suppressed) && thrown.suppressed.includes(cleanupErr)
      );
      assert.strictEqual(leftoverTemps.length, 1);
    } finally {
      fs.renameSync = origRename;
      fs.unlinkSync = origUnlink;
      for (const tempFile of leftoverTemps) {
        if (fs.existsSync(tempFile)) {
          fs.unlinkSync(tempFile);
        }
      }
    }
  });

  test('Jest reporter writes v2 manifest and results with flaky retries, disabled tests, QA prose preservation, and masked failure messages', () => {
    const projectRoot = kindRoot('jest-proj');
    const manifestOut = path.join(projectRoot, 'out', 'jest-manifest.ndjson');
    const resultsOut = path.join(projectRoot, 'out', 'jest-results.ndjson');

    const reporter = new VeridgerJestReporter(
      { rootDir: projectRoot },
      { manifestOut, resultsOut, projectRoot }
    );
    reporter.onRunStart();
    reporter.onTestFileResult(null, {
      testFilePath: path.join(projectRoot, 'src', 'cart.test.ts'),
      testResults: [
        {
          fullName: 'Cart adds item',
          ancestorTitles: ['Cart'],
          title: 'adds item (ACME-T-0001)',
          status: 'passed',
          duration: 12.4,
          invocations: 1,
          failureMessages: [],
          tags: ['unit', 'fast']
        },
        {
          fullName: 'Cart retries network mock',
          ancestorTitles: ['Cart'],
          title: 'retries network mock',
          status: 'passed',
          duration: 34,
          invocations: 3,
          retryReasons: ['\u001B[31mError: timed out ACME-I-0011\u001B[0m\n  at stack:1'],
          failureMessages: []
        },
        {
          fullName: 'Cart disabled case',
          ancestorTitles: ['Cart'],
          title: 'disabled case',
          status: 'pending',
          duration: 0,
          failureMessages: []
        },
        {
          fullName: 'Cart todo case',
          ancestorTitles: ['Cart'],
          title: 'todo case',
          status: 'todo',
          duration: 0,
          failureMessages: []
        },
        {
          fullName: 'Cart fails assertion',
          ancestorTitles: ['Cart'],
          title: 'fails assertion',
          status: 'failed',
          duration: 8,
          invocations: 2,
          failureMessages: ['Error: expect(received).toBe(expected) ACME-I-0099\nExpected: 2\nReceived: 1'],
          failureDetails: [{ matcherResult: { pass: false } }]
        },
        {
          fullName: 'Cart crashes with type error',
          ancestorTitles: ['Cart'],
          title: 'crashes with type error',
          status: 'failed',
          duration: 4,
          invocations: 1,
          failureMessages: ['TypeError: cannot read properties of undefined\n  at cart.ts:10'],
          failureDetails: [{ name: 'TypeError' }]
        }
      ]
    });
    reporter.onTestFileResult(null, {
      testFilePath: path.join(projectRoot, 'src', 'broken.test.ts'),
      testResults: [],
      testExecError: { message: 'SyntaxError: Unexpected token' }
    });
    reporter.onRunComplete();

    const rawManifest = fs.readFileSync(manifestOut, 'utf8');
    const rawResults = fs.readFileSync(resultsOut, 'utf8');
    assert.strictEqual(rawResults.includes('ACME-'), false);
    assert.strictEqual(rawManifest.includes('project_id'), false);
    assert.strictEqual(rawResults.includes('project_id'), false);

    const mLines = readNdjson(manifestOut);
    assert.strictEqual(mLines[0].format_version, 2);
    assert.strictEqual(mLines[0].kind, 'header');
    assert.strictEqual(mLines[0].tool, 'veridger-jest-reporter');
    assert.strictEqual(mLines[0].tool_version, manifest.DEFAULT_TOOL_VERSION);
    const mByRef = new Map(mLines.slice(1).map((r) => [r.test_ref, r]));
    assert.strictEqual(mByRef.get('Cart adds item').case_kind, 'UNIT');
    assert.strictEqual(mByRef.get('Cart adds item').title, 'adds item (ACME-T-0001)');
    assert.strictEqual(mByRef.get('Cart adds item').purpose, 'adds item (ACME-T-0001)');
    assert.strictEqual(mByRef.get('Cart adds item').path, 'src/cart.test.ts');
    assert.deepStrictEqual(mByRef.get('Cart adds item').tags, ['fast', 'unit']);
    assert.strictEqual(mByRef.get('Cart adds item').disabled, undefined);
    assert.strictEqual(mByRef.get('Cart disabled case').disabled, true);
    assert.strictEqual(mByRef.get('Cart todo case').disabled, true);

    const rLines = readNdjson(resultsOut);
    const rByRef = new Map(rLines.slice(1).map((r) => [r.test_ref, r]));
    assert.deepStrictEqual(rByRef.get('Cart adds item'), {
      format_version: 2,
      kind: 'result',
      test_ref: 'Cart adds item',
      outcome: 'PASS',
      duration_ms: 12
    });
    assert.deepStrictEqual(rByRef.get('Cart retries network mock'), {
      format_version: 2,
      kind: 'result',
      test_ref: 'Cart retries network mock',
      outcome: 'PASS',
      flaky: true,
      attempts: 3,
      duration_ms: 34,
      message: 'Error: timed out [id]'
    });
    assert.strictEqual(rByRef.get('Cart disabled case').outcome, 'SKIP');
    assert.strictEqual(rByRef.get('Cart fails assertion').outcome, 'FAIL');
    assert.strictEqual(rByRef.get('Cart fails assertion').attempts, 2);
    assert.strictEqual(rByRef.get('Cart fails assertion').message, 'Error: expect(received).toBe(expected) [id]');
    assert.strictEqual(rByRef.get('Cart crashes with type error').outcome, 'ERROR');
    assert.strictEqual(rByRef.get('src/broken.test.ts').outcome, 'ERROR');
  });

  test('Vitest reporter handles both v1/v2 onFinished and v3/v4 onTestRunEnd APIs in NDJSON v2', () => {
    const projectRoot = kindRoot('vitest-proj');
    const m1 = path.join(projectRoot, 'out', 'v2-manifest.ndjson');
    const r1 = path.join(projectRoot, 'out', 'v2-results.ndjson');

    const v2Reporter = new VeridgerVitestReporter({ manifestOut: m1, resultsOut: r1 });
    v2Reporter.onInit({ config: { root: projectRoot } });
    v2Reporter.onFinished([
      {
        filepath: path.join(projectRoot, 'src', 'order.spec.ts'),
        mode: 'run',
        tasks: [
          {
            type: 'suite',
            name: 'Order',
            mode: 'run',
            tasks: [
              {
                type: 'test',
                name: 'creates order',
                mode: 'run',
                meta: { tags: ['checkout'], veridger: { kind: 'E2E', priority: 'P1' } },
                result: { state: 'pass', duration: 9, retryCount: 0 }
              },
              {
                type: 'test',
                name: 'retries payment',
                mode: 'run',
                result: { state: 'pass', duration: 45, retryCount: 1, errors: [{ message: 'gateway busy ACME-I-0002' }] }
              },
              {
                type: 'test',
                name: 'skipped in source',
                mode: 'skip',
                result: { state: 'skip' }
              },
              {
                type: 'test',
                name: 'skipped at runtime',
                mode: 'run',
                result: { state: 'skip' }
              }
            ]
          }
        ]
      }
    ]);

    const m1ByRef = new Map(readNdjson(m1).slice(1).map((r) => [r.test_ref, r]));
    const r1ByRef = new Map(readNdjson(r1).slice(1).map((r) => [r.test_ref, r]));
    assert.strictEqual(m1ByRef.get('Order creates order').case_kind, 'E2E');
    assert.strictEqual(m1ByRef.get('Order creates order').priority, 'P1');
    assert.strictEqual(m1ByRef.get('Order creates order').framework, 'vitest');
    assert.deepStrictEqual(m1ByRef.get('Order creates order').tags, ['checkout']);
    assert.strictEqual(m1ByRef.get('Order skipped in source').disabled, true);
    assert.strictEqual(m1ByRef.get('Order skipped at runtime').disabled, undefined);
    assert.strictEqual(r1ByRef.get('Order retries payment').outcome, 'PASS');
    assert.strictEqual(r1ByRef.get('Order retries payment').flaky, true);
    assert.strictEqual(r1ByRef.get('Order retries payment').attempts, 2);
    assert.strictEqual(r1ByRef.get('Order retries payment').message, 'gateway busy [id]');
    assert.strictEqual(r1ByRef.get('Order skipped in source').outcome, 'SKIP');
    assert.strictEqual(r1ByRef.get('Order skipped at runtime').outcome, 'SKIP');

    const m2 = path.join(projectRoot, 'out', 'v3-manifest.ndjson');
    const r2 = path.join(projectRoot, 'out', 'v3-results.ndjson');
    const v3Reporter = new VeridgerVitestReporter({ manifestOut: m2, resultsOut: r2, projectRoot });
    v3Reporter.onInit({ config: { root: projectRoot } });
    v3Reporter.onTestRunEnd([
      {
        relativeModuleId: 'src/cart.spec.ts',
        children: {
          allTests: () => [
            {
              fullName: 'Cart > v3 flaky',
              name: 'v3 flaky',
              parent: { type: 'suite', name: 'Cart', parent: null },
              options: { mode: 'run' },
              meta: () => ({ tags: ['e2e'] }),
              result: () => ({ state: 'passed', errors: [{ message: 'retry once' }] }),
              diagnostic: () => ({ duration: 22, retryCount: 1, flaky: true })
            },
            {
              fullName: 'Cart > v3 todo',
              name: 'v3 todo',
              parent: { type: 'suite', name: 'Cart', parent: null },
              options: { mode: 'todo' },
              meta: () => ({}),
              result: () => ({ state: 'skipped' }),
              diagnostic: () => ({})
            }
          ]
        }
      }
    ]);

    const m2ByRef = new Map(readNdjson(m2).slice(1).map((r) => [r.test_ref, r]));
    const r2ByRef = new Map(readNdjson(r2).slice(1).map((r) => [r.test_ref, r]));
    assert.strictEqual(m2ByRef.get('Cart v3 todo').disabled, true);
    assert.strictEqual(r2ByRef.get('Cart v3 flaky').flaky, true);
    assert.strictEqual(r2ByRef.get('Cart v3 flaky').attempts, 2);
  });

  test('Static JS/TS test discovery collects nested suites, JSDoc purposes, skip/xit/todo, and never executes user code', () => {
    const projectRoot = kindRoot('discover-proj', 'src/** = INT\n');
    const srcDir = path.join(projectRoot, 'src');
    fs.mkdirSync(srcDir, { recursive: true });
    const fixtureFile = path.join(srcDir, 'cart.test.ts');
    fs.writeFileSync(
      fixtureFile,
      [
        "throw new Error('must never execute during discovery');",
        "// it('commented out', () => {});",
        "/* test('block commented', () => {}); */",
        "describe('Cart', () => {",
        "  /**",
        "   * Ensures cart increments count when adding an item for ACME-S-0005.",
        "   * @owner qa",
        "   */",
        "  it('adds an item', () => { const re = /foo\\/bar/; });",
        "  test.skip('skips directly', () => {});",
        "  xit('classic xit', () => {});",
        "  test.todo('planned todo');",
        "  describe.skip('Disabled group', () => {",
        "    it('inherits disabled', () => {});",
        "  });",
        "  xdescribe('Classic disabled group', () => {",
        "    test('also disabled', () => {});",
        "  });",
        "  it.each([1, 2])('handles %i', () => {});",
        "});"
      ].join('\n'),
      'utf8'
    );

    const out = path.join(projectRoot, 'manifest.ndjson');
    const count = discover.runCli([`--out=${out}`, `--root=${projectRoot}`, srcDir], 'jest');
    assert.strictEqual(count, 7);

    const lines = readNdjson(out);
    assert.strictEqual(lines[0].format_version, 2);
    assert.strictEqual(lines[0].tool, 'veridger-jest-discover');
    const byRef = new Map(lines.slice(1).map((r) => [r.test_ref, r]));
    assert.strictEqual(byRef.get('Cart adds an item').case_kind, 'INT');
    assert.strictEqual(
      byRef.get('Cart adds an item').purpose,
      'Ensures cart increments count when adding an item for ACME-S-0005.'
    );
    assert.strictEqual(byRef.get('Cart adds an item').disabled, undefined);
    assert.strictEqual(byRef.get('Cart adds an item').path, 'src/cart.test.ts');
    assert.strictEqual(byRef.get('Cart skips directly').disabled, true);
    assert.strictEqual(byRef.get('Cart classic xit').disabled, true);
    assert.strictEqual(byRef.get('Cart planned todo').disabled, true);
    assert.strictEqual(byRef.get('Cart Disabled group inherits disabled').disabled, true);
    assert.strictEqual(byRef.get('Cart Classic disabled group also disabled').disabled, true);
    assert.strictEqual(byRef.get('Cart handles %i').disabled, undefined);
  });

  test('veridgerCase SDK attaches normalized QA metadata, wraps frozen functions, and rejects ledger IDs in testRef', () => {
    assert.strictEqual(sdk.SDK_VERSION, BUILD_VERSION);
    const fn = sdk.veridgerCase(
      {
        kind: 'SEC',
        testRef: 'auth.login.stable',
        title: 'Login check (PRJ-S-0001)',
        purpose: 'Verify login flow for PRJ-S-0001',
        preconditions: 'Account exists',
        steps: '1. Submit credentials',
        expectedResult: '200 OK',
        priority: 'P1',
        tags: ['security', 'auth', 'security']
      },
      (x) => x * 2
    );
    assert.strictEqual(fn(21), 42);
    const meta = sdk.getVeridgerCaseMeta(fn);
    assert.deepStrictEqual(meta, {
      kind: 'SEC',
      testRef: 'auth.login.stable',
      title: 'Login check (PRJ-S-0001)',
      purpose: 'Verify login flow for PRJ-S-0001',
      preconditions: 'Account exists',
      steps: '1. Submit credentials',
      expectedResult: '200 OK',
      priority: 'P1',
      tags: ['auth', 'security']
    });
    assert.strictEqual(sdk.getVeridgerCaseMeta(() => {}), null);

    const frozen = Object.freeze(() => 'ok');
    const wrapped = sdk.veridgerCase({ testRef: 'frozen.case' }, frozen);
    assert.strictEqual(wrapped(), 'ok');
    assert.strictEqual(sdk.getVeridgerCaseMeta(wrapped)?.testRef, 'frozen.case');

    const sealed = () => 'sealed-ok';
    sealed.tag = 7;
    Object.seal(sealed);
    const registeredSealed = sdk.veridgerCase({ testRef: 'sealed.case', tags: ['safe'] }, sealed);
    assert.strictEqual(registeredSealed(), 'sealed-ok');
    assert.strictEqual(registeredSealed.tag, 7);
    assert.deepStrictEqual(sdk.getVeridgerCaseMeta(registeredSealed), {
      kind: null,
      testRef: 'sealed.case',
      title: null,
      purpose: null,
      preconditions: null,
      steps: null,
      expectedResult: null,
      priority: null,
      tags: ['safe']
    });

    const nonExt = Object.preventExtensions(() => 'non-extensible-ok');
    const registeredNonExt = sdk.veridgerCase({ testRef: 'non_extensible.case' }, nonExt);
    assert.strictEqual(registeredNonExt(), 'non-extensible-ok');
    assert.strictEqual(sdk.getVeridgerCaseMeta(registeredNonExt)?.testRef, 'non_extensible.case');

    assert.throws(() => sdk.veridgerCase({ testRef: 'PRJ-I-0001' }, () => {}), /ledger ID/i);
    assert.throws(() => sdk.veridgerCase({ testRef: 'PRJ-TC-UNIT-0001' }, () => {}), /ledger ID/i);
    assert.throws(() => sdk.veridgerCase({ kind: 'unit' }, () => {}), /case_kind/i);
    assert.throws(() => sdk.veridgerCase({ priority: 'P9' }, () => {}), /priority/i);
    assert.throws(() => sdk.veridgerCase({ testRef: 'valid' }, 'not-a-fn'), TypeError);
  });

  test('Static discovery extracts veridgerCase QA metadata and node:test { skip: true } / { todo: true } options', () => {
    const projectRoot = kindRoot('sdk-discover');
    const srcDir = path.join(projectRoot, 'test');
    fs.mkdirSync(srcDir, { recursive: true });
    const file = path.join(srcDir, 'auth.test.js');
    fs.writeFileSync(
      file,
      [
        "const test = require('node:test');",
        "const { veridgerCase } = require('./veridger-sdk.js');",
        "const fakeRegex = /test(\"not a test\")/;",
        "const ratio = 10 / 2;",
        "describe('Auth', () => {",
        "  it('rejects expired', veridgerCase({ kind: 'SEC', testRef: 'auth.expired', title: 'Expired token rejected (PRJ-S-0010)', purpose: 'Reject expired JWT', preconditions: 'Expired token', steps: '1. Call API', expectedResult: '401', priority: 'P1', tags: ['sec', 'fast'] }, () => {}));",
        "  test('skipped node test', { skip: true }, () => {});",
        "  test('todo node test', { todo: 'later' }, () => {});",
        "});"
      ].join('\n'),
      'utf8'
    );
    const discovered = discover.discoverFiles([srcDir], { projectRoot, framework: 'node-test' });
    const byRef = new Map(discovered.map((c) => [c.testRef, c]));
    assert.strictEqual(discovered.length, 3);
    assert.strictEqual(byRef.get('auth.expired').caseKind, 'SEC');
    assert.strictEqual(byRef.get('auth.expired').title, 'Expired token rejected (PRJ-S-0010)');
    assert.strictEqual(byRef.get('auth.expired').purpose, 'Reject expired JWT');
    assert.strictEqual(byRef.get('auth.expired').preconditions, 'Expired token');
    assert.strictEqual(byRef.get('auth.expired').steps, '1. Call API');
    assert.strictEqual(byRef.get('auth.expired').expectedResult, '401');
    assert.strictEqual(byRef.get('auth.expired').priority, 'P1');
    assert.deepStrictEqual(byRef.get('auth.expired').tags, ['fast', 'sec']);
    assert.strictEqual(byRef.get('auth.expired').disabled, false);
    assert.strictEqual(byRef.get('Auth skipped node test').disabled, true);
    assert.strictEqual(byRef.get('Auth todo node test').disabled, true);
  });

  test('node:test custom reporter collects leaf events and skips parent suite wrappers', () => {
    const projectRoot = kindRoot('node-rep');
    const testFile = path.join(projectRoot, 'test', 'math.test.js');
    const events = [
      { type: 'test:start', data: { name: 'Math', nesting: 0, file: testFile } },
      { type: 'test:start', data: { name: 'adds', nesting: 1, file: testFile } },
      { type: 'test:pass', data: { name: 'adds', nesting: 1, file: testFile, details: { duration_ms: 4.2 } } },
      { type: 'test:start', data: { name: 'fails assertion', nesting: 1, file: testFile } },
      {
        type: 'test:fail',
        data: {
          name: 'fails assertion',
          nesting: 1,
          file: testFile,
          details: { duration_ms: 1.5, error: { code: 'ERR_ASSERTION', message: 'expected 2 to equal 3' } }
        }
      },
      { type: 'test:start', data: { name: 'skipped case', nesting: 1, file: testFile } },
      { type: 'test:pass', data: { name: 'skipped case', nesting: 1, file: testFile, skip: 'pending' } },
      { type: 'test:fail', data: { name: 'Math', nesting: 0, file: testFile } }
    ];
    const out = nodeReporter.collectNodeTestEvents(events, { projectRoot });
    assert.strictEqual(out.cases.length, 3);
    const byRef = new Map(out.results.map((r) => [r.testRef, r]));
    assert.strictEqual(byRef.get('Math adds').outcome, 'PASS');
    assert.strictEqual(byRef.get('Math fails assertion').outcome, 'FAIL');
    assert.strictEqual(byRef.get('Math skipped case').outcome, 'SKIP');
    const caseByRef = new Map(out.cases.map((c) => [c.testRef, c]));
    assert.strictEqual(caseByRef.get('Math skipped case').disabled, true);
    assert.strictEqual(caseByRef.get('Math adds').path, 'test/math.test.js');

    // Parallel test files interleaving events must keep independent nesting stacks
    const fileA = path.join(projectRoot, 'test', 'alpha.test.js');
    const fileB = path.join(projectRoot, 'test', 'beta.test.js');
    const interleaved = [
      { type: 'test:start', data: { name: 'Alpha', nesting: 0, file: fileA } },
      { type: 'test:start', data: { name: 'Beta', nesting: 0, file: fileB } },
      { type: 'test:start', data: { name: 'case A', nesting: 1, file: fileA } },
      { type: 'test:start', data: { name: 'case B', nesting: 1, file: fileB } },
      { type: 'test:pass', data: { name: 'case A', nesting: 1, file: fileA, details: { duration_ms: 1 } } },
      { type: 'test:pass', data: { name: 'case B', nesting: 1, file: fileB, details: { duration_ms: 2 } } },
      { type: 'test:pass', data: { name: 'Alpha', nesting: 0, file: fileA } },
      { type: 'test:pass', data: { name: 'Beta', nesting: 0, file: fileB } }
    ];
    const parallelOut = nodeReporter.collectNodeTestEvents(interleaved, { projectRoot });
    assert.deepStrictEqual(parallelOut.cases.map((c) => c.testRef).sort(), ['Alpha case A', 'Beta case B']);
  });

  test('JS static parser handles options, arrow bodies, nested objects, templates, subtests, and tag merges accurately', () => {
    const projectRoot = kindRoot('lexer-edge-proj');
    const srcDir = path.join(projectRoot, 'tests');
    fs.mkdirSync(srcDir, { recursive: true });
    const f1 = path.join(srcDir, 'edge_test.js');
    fs.writeFileSync(
      f1,
      [
        '\uFEFFconst test = require(\'node:test\');',
        'const { veridgerCase } = require(\'./veridger-sdk.js\');',
        'const tricky = `${"}" + `it("INJECTED_FAKE", () => {})`}`;',
        'test(\'active with skip in body\', () => { const opts = { skip: true }; return opts; });',
        'test(\'empty skip string\', { skip: \'\' }, () => {});',
        'describe(\'SuiteOpts\', { timeout: 5000 }, () => {',
        '  it(\'child\', () => {});',
        '});',
        'describe(\'SkippedSuite\', { skip: true }, () => {',
        '  it(\'disabled child\', () => {});',
        '});',
        'it(\'nested object meta\', veridgerCase({ testRef: \'real.ref\', tags: [\'one\'] }, () => {}));',
        'test(\'outer parent\', async (t) => {',
        '  await t.test(\'inner child\', () => {});',
        '  await t.test(\'inner custom\', veridgerCase({ testRef: \'sub.custom\', title: \'Custom Sub\', tags: [\'sub\'] }, () => {}));',
        '});',
        'it(\'wrapped tag\', veridgerCase({ testRef: \'wrapped.ref\', tags: [\'ok\', (\'p\'), ((\'q\'))] }, () => {}));'
      ].join('\n'),
      'utf8'
    );
    const f2 = path.join(srcDir, 'test_dup.js');
    fs.writeFileSync(
      f2,
      "it('dup meta', veridgerCase({ testRef: 'real.ref', tags: ['two'] }, () => {}));\n",
      'utf8'
    );

    const discovered = discover.discoverFiles([srcDir], { projectRoot, framework: 'node-test' });
    const byRef = new Map(discovered.map((c) => [c.testRef, c]));
    assert.strictEqual(byRef.has('INJECTED_FAKE'), false);
    assert.strictEqual(byRef.has('hijacked.ref'), false);
    assert.strictEqual(byRef.has('outer parent'), false);
    assert.strictEqual(byRef.get('active with skip in body').disabled, false);
    assert.strictEqual(byRef.get('empty skip string').disabled, false);
    assert.strictEqual(byRef.get('SuiteOpts child').disabled, false);
    assert.strictEqual(byRef.get('SkippedSuite disabled child').disabled, true);
    assert.deepStrictEqual(byRef.get('real.ref').tags, ['one', 'two']);
    assert.strictEqual(byRef.get('outer parent inner child').disabled, false);
    assert.strictEqual(byRef.get('sub.custom').title, 'Custom Sub');
    assert.deepStrictEqual(byRef.get('sub.custom').tags, ['sub']);
    // a string literal in parentheses is that string, as the running test gets it; it is neither dropped nor refused
    assert.deepStrictEqual(byRef.get('wrapped.ref').tags, ['ok', 'p', 'q']);

    // metadata that only the running test knows is refused, never dropped or read as something else
    assertRefusals([
      ["veridgerCase({ testRef: 'real.ref', tags: ['one', { testRef: 'hijacked.ref' }] }, () => {})", /'tags' must list string literals only/],
      ["veridgerCase({ testRef: 'real.ref', tags: ['one', ('a' + b)] }, () => {})", /'tags' must list string literals only/],
      ["veridgerCase({ testRef: 'real.ref', tags: ['one', (tag())] }, () => {})", /'tags' must list string literals only/],
      ["veridgerCase({ ['key']: 'old.ref' }, () => {})", /computed keys/],
      ["veridgerCase({ [k]: 'old.ref' }, () => {})", /computed keys/],
      ['veridgerCase(meta, () => {})', /must be an object literal/],
      ["veridgerCase({ ...base, testRef: 'x' }, () => {})", /object spread/],
      ['veridgerCase({ kind: v }, () => {})', /the value of 'kind' must be a string literal/],
      ["veridgerCase({ kind: 'SEC' + x }, () => {})", /the value of 'kind' must be a string literal/],
      ['veridgerCase({ kind }, () => {})', /'kind' must be written as a key/],
      ['veridgerCase({ key }, () => {})', /old field 'key'/],
      ["veridgerCase({ testRef: 'ok', tags: list }, () => {})", /the value of 'tags' must be a string literal/]
    ], (call) => {
      const file = path.join(srcDir, 'refused.test.js');
      fs.writeFileSync(file, `it('dynamic', ${call});\n`, 'utf8');
      discover.discoverFiles([file], { projectRoot, framework: 'jest' });
    });
    const single = path.join(srcDir, 'single.test.js');
    fs.writeFileSync(single, "it('one tag', veridgerCase({ testRef: 'one.tag', tags: 'solo', priority: null }, () => {}));\n", 'utf8');
    assert.deepStrictEqual(discover.discoverFiles([single], { projectRoot, framework: 'jest' })[0].tags, ['solo']);
  });

  test('Jest and Vitest reporters honor veridgerCase metadata and JSDoc from source files', () => {
    const projectRoot = kindRoot('sdk-reporters');
    const srcFile = path.join(projectRoot, 'src', 'auth.test.js');
    fs.mkdirSync(path.dirname(srcFile), { recursive: true });
    fs.writeFileSync(
      srcFile,
      [
        "describe('Auth', () => {",
        "  /** Ensures expired tokens are refused for ACME-S-0009. */",
        "  it('rejects expired', veridgerCase({ kind: 'SEC', testRef: 'auth.expired', title: 'Expired rejected', priority: 'P1', tags: ['sec'] }, () => {}));",
        "});"
      ].join('\n'),
      'utf8'
    );

    const jMan = path.join(projectRoot, 'out', 'j-manifest.ndjson');
    const jRes = path.join(projectRoot, 'out', 'j-results.ndjson');
    const jestRep = new VeridgerJestReporter({ rootDir: projectRoot }, { manifestOut: jMan, resultsOut: jRes, projectRoot });
    jestRep.onRunStart();
    jestRep.onTestFileResult(null, {
      testFilePath: srcFile,
      testResults: [
        { fullName: 'Auth rejects expired', ancestorTitles: ['Auth'], title: 'rejects expired', status: 'passed', duration: 5, failureMessages: [] }
      ]
    });
    jestRep.onRunComplete();
    const jCases = readNdjson(jMan).slice(1);
    assert.strictEqual(jCases[0].case_kind, 'SEC');
    assert.strictEqual(jCases[0].test_ref, 'auth.expired');
    assert.strictEqual(jCases[0].title, 'Expired rejected');
    assert.strictEqual(jCases[0].purpose, 'Ensures expired tokens are refused for ACME-S-0009.');
    assert.strictEqual(jCases[0].priority, 'P1');
    assert.deepStrictEqual(jCases[0].tags, ['sec']);
    assert.strictEqual(readNdjson(jRes)[1].test_ref, 'auth.expired');

    const vMan = path.join(projectRoot, 'out', 'v-manifest.ndjson');
    const vRes = path.join(projectRoot, 'out', 'v-results.ndjson');
    const vitestRep = new VeridgerVitestReporter({ manifestOut: vMan, resultsOut: vRes, projectRoot });
    vitestRep.onInit({ config: { root: projectRoot } });
    vitestRep.onFinished([
      {
        filepath: srcFile,
        mode: 'run',
        tasks: [
          {
            type: 'suite',
            name: 'Auth',
            mode: 'run',
            tasks: [{ type: 'test', name: 'rejects expired', mode: 'run', result: { state: 'pass', duration: 3 } }]
          }
        ]
      }
    ]);
    const vCases = readNdjson(vMan).slice(1);
    assert.strictEqual(vCases[0].case_kind, 'SEC');
    assert.strictEqual(vCases[0].test_ref, 'auth.expired');
    assert.strictEqual(vCases[0].title, 'Expired rejected');
    assert.strictEqual(vCases[0].purpose, 'Ensures expired tokens are refused for ACME-S-0009.');
    assert.deepStrictEqual(vCases[0].tags, ['sec']);
    assert.strictEqual(readNdjson(vRes)[1].test_ref, 'auth.expired');

    const v3Man = path.join(projectRoot, 'out', 'v3-manifest.ndjson');
    const v3Res = path.join(projectRoot, 'out', 'v3-results.ndjson');
    const vitest3Rep = new VeridgerVitestReporter({ manifestOut: v3Man, resultsOut: v3Res, projectRoot });
    vitest3Rep.onInit({ config: { root: projectRoot } });
    vitest3Rep.onTestRunEnd([
      {
        relativeModuleId: 'src/auth.test.js',
        children: {
          allTests: () => [
            {
              fullName: 'Auth rejects expired',
              name: 'rejects expired',
              parent: { type: 'suite', name: 'Auth', parent: { type: 'module' } },
              options: { mode: 'run' },
              meta: () => ({}),
              result: () => ({ state: 'passed' }),
              diagnostic: () => ({ duration: 2 })
            }
          ]
        }
      }
    ]);
    assert.strictEqual(readNdjson(v3Man)[1].test_ref, 'auth.expired');
    assert.strictEqual(readNdjson(v3Res)[1].test_ref, 'auth.expired');
  });

  test('Real node --test with veridger-node-reporter matches veridgerCase, nested subtests, hook failures, and 2nd-file crashes', () => {
    const projectRoot = kindRoot('real-node-test');
    const testDir = path.join(projectRoot, 'test');
    fs.mkdirSync(testDir, { recursive: true });
    const sdkPath = path.resolve(__dirname, 'veridger-sdk.js').replace(/\\/g, '/');
    const reporterPath = path.resolve(__dirname, 'veridger-node-reporter.js');

    const okAndSubFile = path.join(testDir, '01_sdk_sub.test.js');
    fs.writeFileSync(
      okAndSubFile,
      [
        "const { test } = require('node:test');",
        "const assert = require('node:assert');",
        `const { veridgerCase } = require('${sdkPath}');`,
        "/** Verifies custom auth flow for ACME-S-0020. */",
        "test('custom key test', veridgerCase({ kind: 'SEC', testRef: 'auth.custom_ref', title: 'Custom Auth', priority: 'P1', tags: ['sec'] }, () => {",
        "  assert.strictEqual(1 + 1, 2);",
        "}));",
        "test('outer parent', async (t) => {",
        "  await t.test('inner child', () => {",
        "    assert.strictEqual(2 + 2, 4);",
        "  });",
        "});"
      ].join('\n'),
      'utf8'
    );

    const hookFailFile = path.join(testDir, '02_hook_fail.test.js');
    fs.writeFileSync(
      hookFailFile,
      [
        "const { describe, it, after } = require('node:test');",
        "const assert = require('node:assert');",
        "describe('HookSuite', () => {",
        "  it('passes leaf', () => { assert.ok(true); });",
        "  after(() => { throw new Error('teardown explosion'); });",
        "});"
      ].join('\n'),
      'utf8'
    );

    const secondFileCrash = path.join(testDir, '03_crash.test.js');
    fs.writeFileSync(secondFileCrash, "throw new Error('second file load crash');\n", 'utf8');

    const manifestOut = path.join(projectRoot, 'out', 'node-manifest.ndjson');
    const resultsOut = path.join(projectRoot, 'out', 'node-results.ndjson');

    const reporterUrl = url.pathToFileURL(reporterPath).href;

    /** @type {import('node:child_process').SpawnSyncOptionsWithStringEncoding} */
    const runOptions = {
      cwd: projectRoot,
      env: Object.assign({}, process.env, {
        VERIDGER_MANIFEST_OUT: manifestOut,
        VERIDGER_RESULTS_OUT: resultsOut,
        VERIDGER_PROJECT_ROOT: projectRoot
      }),
      encoding: 'utf8'
    };
    const proc = childProcess.spawnSync(
      process.execPath,
      ['--test', `--test-reporter=${reporterUrl}`, okAndSubFile, hookFailFile, secondFileCrash],
      runOptions
    );
    assert.notStrictEqual(proc.status, 0, 'node --test must exit non-zero on hook/file failures');
    assert.strictEqual(fs.existsSync(manifestOut), true, `manifest missing; stderr=${proc.stderr}`);
    assert.strictEqual(fs.existsSync(resultsOut), true, `results missing; stderr=${proc.stderr}`);

    const discovered = discover.discoverFiles([okAndSubFile], { projectRoot, framework: 'node-test' });
    const discoveredRefs = discovered.map((c) => c.testRef).sort();
    assert.deepStrictEqual(discoveredRefs, ['auth.custom_ref', 'outer parent inner child']);

    const mByRef = new Map(readNdjson(manifestOut).slice(1).map((r) => [r.test_ref, r]));
    const rByRef = new Map(readNdjson(resultsOut).slice(1).map((r) => [r.test_ref, r]));

    assert.strictEqual(mByRef.get('auth.custom_ref').case_kind, 'SEC');
    assert.strictEqual(mByRef.get('auth.custom_ref').title, 'Custom Auth');
    assert.strictEqual(mByRef.get('auth.custom_ref').purpose, 'Verifies custom auth flow for ACME-S-0020.');
    assert.strictEqual(mByRef.get('auth.custom_ref').priority, 'P1');
    assert.deepStrictEqual(mByRef.get('auth.custom_ref').tags, ['sec']);
    assert.strictEqual(rByRef.get('auth.custom_ref').outcome, 'PASS');
    assert.strictEqual(rByRef.get('outer parent inner child').outcome, 'PASS');

    // Hook failure after passing leaf MUST be recorded as ERROR, never false 100% PASS
    assert.strictEqual(rByRef.get('HookSuite passes leaf').outcome, 'PASS');
    assert.strictEqual(rByRef.get('HookSuite').outcome, 'ERROR');
    assert.strictEqual(rByRef.get('HookSuite').message, 'teardown explosion');

    // 2nd/3rd file top-level load crash MUST be recorded as failure
    assert.ok(rByRef.has('test/03_crash.test.js'), 'crashed file must be present in results');
    assert.notStrictEqual(rByRef.get('test/03_crash.test.js').outcome, 'PASS');
  });

  test('Distinct tests sharing test_ref give one result that never hides a failure, and Jest/Vitest/node hook failures are always recorded', () => {
    const projectRoot = kindRoot('hook-and-dup-proj');

    // 1) node:test: distinct files with same test name (PASS + FAIL) must NOT fold to flaky PASS,
    //    and a suite with BOTH a failing leaf AND a failing after() hook must still record the hook ERROR.
    const fileA = path.join(projectRoot, 'test', 'a.test.js');
    const fileB = path.join(projectRoot, 'test', 'b.test.js');
    const dupNodeOut = nodeReporter.collectNodeTestEvents([
      { type: 'test:start', data: { name: 'renders', nesting: 0, file: fileA } },
      { type: 'test:pass', data: { name: 'renders', nesting: 0, file: fileA } },
      { type: 'test:start', data: { name: 'renders', nesting: 0, file: fileB } },
      { type: 'test:fail', data: { name: 'renders', nesting: 0, file: fileB, details: { error: { code: 'ERR_ASSERTION', message: 'mismatch' } } } },
      { type: 'test:start', data: { name: 'BothFail', nesting: 0, file: fileB } },
      { type: 'test:start', data: { name: 'leaf fails', nesting: 1, file: fileB } },
      { type: 'test:fail', data: { name: 'leaf fails', nesting: 1, file: fileB, details: { error: { code: 'ERR_ASSERTION', message: 'leaf bad' } } } },
      { type: 'test:fail', data: { name: 'BothFail', nesting: 0, file: fileB, details: { error: { failureType: 'hookFailed', message: 'after hook boom' } } } }
    ], { projectRoot });
    // One result per test_ref (the server refuses a ref listed twice); the failing one makes it FAIL, not flaky PASS
    const renderOutcomes = dupNodeOut.results.filter((r) => r.testRef === 'renders');
    assert.deepStrictEqual(renderOutcomes.map((r) => [r.outcome, r.flaky, r.attempts]), [['FAIL', false, 2]]);
    const hookRow = dupNodeOut.results.find((r) => r.testRef === 'BothFail');
    assert.ok(hookRow, 'suite hook failure must be recorded even when a child leaf also failed');
    assert.strictEqual(hookRow.outcome, 'ERROR');
    assert.strictEqual(hookRow.message, 'after hook boom');

    // 2) Jest: `afterAll` testExecError WITH passing assertions must record ERROR, and duplicate test_refs must not fold to flaky PASS
    const jRes = path.join(projectRoot, 'out', 'jest-hook-dup.ndjson');
    const jRep = new VeridgerJestReporter({ rootDir: projectRoot }, { resultsOut: jRes, projectRoot });
    jRep.onRunStart();
    jRep.onTestFileResult(null, {
      testFilePath: path.join(projectRoot, 'src', 'hooky.test.js'),
      testResults: [
        { fullName: 'Hooky passes leaf', ancestorTitles: ['Hooky'], title: 'passes leaf', status: 'passed', duration: 2, failureMessages: [] },
        { fullName: 'dup.case', ancestorTitles: [], title: 'dup.case', status: 'passed', duration: 1, failureMessages: [] },
        { fullName: 'dup.case', ancestorTitles: [], title: 'dup.case', status: 'failed', duration: 1, failureMessages: ['assert fail'] }
      ],
      testExecError: { message: 'afterAll teardown failed' }
    });
    jRep.onRunComplete();
    const jRows = readNdjson(jRes).slice(1);
    const jDup = jRows.filter((r) => r.test_ref === 'dup.case');
    assert.deepStrictEqual(jDup.map((r) => [r.outcome, r.flaky === true, r.attempts]), [['FAIL', false, 2]]);
    assert.strictEqual(new Set(jRows.map((r) => r.test_ref)).size, jRows.length, 'one result line per test_ref');
    const jHook = jRows.find((r) => r.test_ref === 'src/hooky.test.js');
    assert.ok(jHook, 'Jest testExecError must be recorded even when assertions.length > 0');
    assert.strictEqual(jHook.outcome, 'ERROR');
    assert.strictEqual(jHook.message, 'afterAll teardown failed');

    // 3) Vitest v2: suite `afterAll`/`beforeAll` errors with child tasks must record ERROR
    const v2Res = path.join(projectRoot, 'out', 'vitest-v2-hook.ndjson');
    const v2Rep = new VeridgerVitestReporter({ resultsOut: v2Res, projectRoot });
    v2Rep.onInit({ config: { root: projectRoot } });
    v2Rep.onFinished([
      {
        filepath: path.join(projectRoot, 'src', 'v2hook.test.js'),
        mode: 'run',
        tasks: [
          {
            type: 'suite',
            name: 'Hooky',
            mode: 'run',
            result: { state: 'fail', errors: [{ message: 'v2 afterAll boom' }] },
            tasks: [{ type: 'test', name: 'passes leaf', mode: 'run', result: { state: 'pass', duration: 1 } }]
          }
        ]
      }
    ]);
    const v2Rows = readNdjson(v2Res).slice(1);
    const v2Hook = v2Rows.find((r) => r.test_ref === 'Hooky');
    assert.ok(v2Hook, 'Vitest v2 suite hook error must be recorded');
    assert.strictEqual(v2Hook.outcome, 'ERROR');
    assert.strictEqual(v2Hook.message, 'v2 afterAll boom');

    // 4) Vitest v3: module/suite errors with passing tests must record ERROR
    const v3Res = path.join(projectRoot, 'out', 'vitest-v3-hook.ndjson');
    const v3Rep = new VeridgerVitestReporter({ resultsOut: v3Res, projectRoot });
    v3Rep.onInit({ config: { root: projectRoot } });
    v3Rep.onTestRunEnd([
      {
        relativeModuleId: 'src/v3hook.test.js',
        errors: () => [{ message: 'v3 module hook boom' }],
        children: {
          allTests: () => [
            {
              fullName: 'Suite passes',
              name: 'passes',
              parent: { type: 'suite', name: 'Suite', parent: { type: 'module' } },
              options: { mode: 'run' },
              meta: () => ({}),
              result: () => ({ state: 'passed' }),
              diagnostic: () => ({ duration: 1 })
            }
          ],
          allSuites: () => [
            {
              fullName: 'Suite',
              name: 'Suite',
              type: 'suite',
              parent: { type: 'module' },
              errors: () => [{ message: 'v3 suite afterAll boom' }]
            }
          ]
        }
      }
    ]);
    const v3Rows = readNdjson(v3Res).slice(1);
    assert.strictEqual(v3Rows.find((r) => r.test_ref === 'src/v3hook.test.js').outcome, 'ERROR');
    assert.strictEqual(v3Rows.find((r) => r.test_ref === 'Suite').outcome, 'ERROR');

    // 5) Vitest v3: a module that failed before any test was collected (an import error) is an ERROR, not nothing
    const v3Empty = path.join(projectRoot, 'out', 'vitest-v3-empty.ndjson');
    const v3EmptyRep = new VeridgerVitestReporter({ resultsOut: v3Empty, projectRoot });
    v3EmptyRep.onInit({ config: { root: projectRoot } });
    v3EmptyRep.onTestRunEnd([
      {
        relativeModuleId: 'src/broken.test.js',
        errors: () => [{ message: 'Cannot find module ./missing' }],
        children: { allTests: () => [], allSuites: () => [] }
      }
    ]);
    const emptyRows = readNdjson(v3Empty).slice(1);
    assert.strictEqual(emptyRows.length, 1);
    assert.strictEqual(emptyRows[0].test_ref, 'src/broken.test.js');
    assert.strictEqual(emptyRows[0].outcome, 'ERROR');
    assert.strictEqual(emptyRows[0].message, 'Cannot find module ./missing');
  });

  test('Vitest 3/4 TestCase fullName with " > " aligns with static discovery, preserves ">" in titles, and applies veridgerCase metadata', () => {
    const projectRoot = kindRoot('vitest34-parity');
    const srcDir = path.join(projectRoot, 'src');
    fs.mkdirSync(srcDir, { recursive: true });
    const specFile = path.join(srcDir, 'auth.spec.ts');
    fs.writeFileSync(
      specFile,
      [
        "const { veridgerCase } = require('./sdk');",
        "describe('Auth', () => {",
        "  describe('Tokens', () => {",
        "    test('rejects expired', veridgerCase({ kind: 'SEC', testRef: 'auth.tokens.expired', title: 'Reject expired' }, () => {}));",
        "    test('a > b comparison', () => {});",
        "  });",
        "});"
      ].join('\n'),
      'utf8'
    );

    const discovered = discover.discoverFiles([srcDir], { projectRoot, framework: 'vitest' });
    const discRefs = discovered.map((c) => c.testRef);
    assert.deepStrictEqual(discRefs, ['auth.tokens.expired', 'Auth Tokens a > b comparison']);

    const mOut = path.join(projectRoot, 'out', 'v34-m.ndjson');
    const rOut = path.join(projectRoot, 'out', 'v34-r.ndjson');
    const reporter = new VeridgerVitestReporter({ manifestOut: mOut, resultsOut: rOut, projectRoot });
    reporter.onInit({ config: { root: projectRoot } });
    const outerSuite = { type: 'suite', name: 'Auth', parent: null };
    const innerSuite = { type: 'suite', name: 'Tokens', parent: outerSuite };
    reporter.onTestRunEnd([
      {
        moduleId: specFile,
        relativeModuleId: 'src/auth.spec.ts',
        children: {
          allTests: () => [
            {
              fullName: 'Auth > Tokens > rejects expired',
              name: 'rejects expired',
              parent: innerSuite,
              options: { mode: 'run' },
              meta: () => ({}),
              result: () => ({ state: 'passed' }),
              diagnostic: () => ({ duration: 3 })
            },
            {
              // ">" inside a test name is kept: the name is built from the parent chain, never split out of fullName
              fullName: 'Auth > Tokens > a > b comparison',
              name: 'a > b comparison',
              parent: innerSuite,
              options: { mode: 'run' },
              meta: () => ({}),
              result: () => ({ state: 'passed' }),
              diagnostic: () => ({ duration: 2 })
            },
            {
              // Embedded ledger ID in a derived test title must be diagnosed & masked without dropping sibling results
              fullName: 'Auth > fix ACME-I-0001 regression',
              name: 'fix ACME-I-0001 regression',
              parent: outerSuite,
              options: { mode: 'run' },
              meta: () => ({}),
              result: () => ({ state: 'passed' }),
              diagnostic: () => ({ duration: 1 })
            }
          ]
        }
      }
    ]);

    const mRows = readNdjson(mOut).slice(1);
    const rRows = readNdjson(rOut).slice(1);
    const mByRef = new Map(mRows.map((c) => [c.test_ref, c]));
    assert.strictEqual(mByRef.get('auth.tokens.expired').case_kind, 'SEC');
    assert.strictEqual(mByRef.get('auth.tokens.expired').title, 'Reject expired');
    assert.ok(mByRef.has('Auth Tokens a > b comparison'));
    assert.ok(mByRef.has('Auth fix [id] regression'));
    assert.strictEqual(rRows.length, 3);
  });

  test('veridgerCase SDK and static discovery both reject the old key/name fields, unknown keys, and object spread', () => {
    const sdk = require('./veridger-sdk.js');
    assert.throws(() => sdk.veridgerCase({ key: 'old.ref' }, () => {}), /old field 'key'.*testRef/);
    assert.throws(() => sdk.veridgerCase({ name: 'old title' }, () => {}), /old field 'name'.*title/);
    assert.throws(() => sdk.veridgerCase({ key: 'old.ref', testRef: 'new.ref' }, () => {}), /old field 'key'/);
    assert.throws(() => sdk.veridgerCase({ unknownProp: 'x' }, () => {}), /unknown metadata field 'unknownProp'/);

    const scanDir = kindRoot('legacy-scan');
    fs.mkdirSync(scanDir, { recursive: true });
    for (const refused of [
      { file: 'legacy-key.test.js', snippet: "test('a', veridgerCase({ key: 'old.ref' }, () => {}));", error: /old field 'key'/ },
      { file: 'legacy-name.test.js', snippet: "test('a', veridgerCase({ name: 'old' }, () => {}));", error: /old field 'name'/ },
      { file: 'unknown.test.js', snippet: "test('a', veridgerCase({ bogus: '1' }, () => {}));", error: /unknown metadata field 'bogus'/ },
      { file: 'spread.test.js', snippet: "test('a', veridgerCase({ ...baseMeta, kind: 'UNIT' }, () => {}));", error: /object spread/ }
    ]) {
      const f = path.join(scanDir, refused.file);
      fs.writeFileSync(f, refused.snippet, 'utf8');
      assert.throws(() => discover.discoverFiles([f], { projectRoot: scanDir, framework: 'jest' }), refused.error);
    }
  });

  test('the rows of a .each test fold into the case static discovery writes, with one result that keeps a failing row', () => {
    const projectRoot = kindRoot('each-fold');
    const specFile = path.join(projectRoot, 'src', 'cart.test.js');
    fs.mkdirSync(path.dirname(specFile), { recursive: true });
    fs.writeFileSync(specFile, [
      "describe('Cart', () => {",
      "  it.each([1, 2])('handles %i', (n) => {});",
      "  test.each([[1, 2]])('adds $a + $b', ({ a, b }) => {});",
      "  it('stays plain', () => {});",
      '});',
      "describe.each(['eu', 'us'])('Region %s', (r) => {",
      "  it('ships', () => {});",
      '});'
    ].join('\n'), 'utf8');
    const statics = discover.discoverFiles([specFile], { projectRoot, framework: 'jest' }).map((c) => c.testRef).sort();
    assert.deepStrictEqual(statics, ['Cart adds $a + $b', 'Cart handles %i', 'Cart stays plain', 'Region %s ships']);

    const out = path.join(projectRoot, 'out', 'each.ndjson');
    const manifestOut = path.join(projectRoot, 'out', 'each-manifest.ndjson');
    const rep = new VeridgerJestReporter({ rootDir: projectRoot }, { resultsOut: out, manifestOut, projectRoot });
    rep.onRunStart();
    const row = (title, ancestors, status) => ({
      fullName: [...ancestors, title].join(' '), ancestorTitles: ancestors, title, status, duration: 1,
      failureMessages: status === 'failed' ? ['row 2 broke'] : []
    });
    rep.onTestFileResult(null, {
      testFilePath: specFile,
      testResults: [
        row('handles 1', ['Cart'], 'passed'),
        row('handles 2', ['Cart'], 'failed'),
        row('adds 1 + 2', ['Cart'], 'passed'),
        row('stays plain', ['Cart'], 'passed'),
        row('ships', ['Region eu'], 'passed'),
        row('ships', ['Region us'], 'passed')
      ]
    });
    rep.onRunComplete();
    const cases = readNdjson(manifestOut).slice(1).map((c) => c.test_ref).sort();
    assert.deepStrictEqual(cases, statics, 'runtime cases are the statically discovered ones');
    const results = new Map(readNdjson(out).slice(1).map((r) => [r.test_ref, r]));
    assert.strictEqual(results.size, 4);
    assert.strictEqual(results.get('Cart handles %i').outcome, 'FAIL');
    assert.strictEqual(results.get('Cart handles %i').message, 'row 2 broke');
    assert.strictEqual(results.get('Cart handles %i').attempts, 2);
    assert.strictEqual(results.get('Region %s ships').outcome, 'PASS');
    assert.strictEqual(results.get('Cart adds $a + $b').outcome, 'PASS');
    assert.strictEqual(results.get('Cart stays plain').outcome, 'PASS');
  });

  test('the shared contract vectors: kind map rules and manifest limits agree with the Java and Python producers', () => {
    /**
     * @type {{
     *   kindMap: {
     *     fileName: string, fallback: string,
     *     valid: {name: string, text: string, cases: {path: string, kind: string}[]}[],
     *     invalid: {text: string, why: string}[]
     *   },
     *   limits: {
     *     formatVersion: number, maxKeyBytes: number, maxTitleChars: number, maxPurposeChars: number,
     *     maxPreconditionsChars: number, maxStepsChars: number, maxExpectedResultChars: number, maxPathChars: number,
     *     maxTagCount: number, maxTagsJoinedChars: number, maxFrameworkChars: number, maxMessageChars: number
     *   }
     * }}
     */
    const vectors = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'contract', 'manifest-vectors.json'), 'utf8'));
    assert.strictEqual(manifest.TEST_KIND_MAP_FILE, vectors.kindMap.fileName);
    let checked = 0;
    for (const map of vectors.kindMap.valid) {
      const kinds = manifest.parseTestKindMap(map.text);
      for (const c of map.cases) {
        assert.strictEqual(kinds.kindOf(c.path), c.kind, `${map.name}: ${c.path}`);
        checked++;
      }
    }
    for (const bad of vectors.kindMap.invalid) {
      assert.throws(() => manifest.parseTestKindMap(bad.text), Error, bad.why);
      checked++;
    }
    assert.ok(checked >= 29);
    assert.strictEqual(manifest.parseTestKindMap('** = INT\n').kindOf(null), vectors.kindMap.fallback);

    const limits = vectors.limits;
    assert.strictEqual(manifest.FORMAT_VERSION, limits.formatVersion);
    assert.strictEqual(manifest.MAX_KEY_BYTES, limits.maxKeyBytes);
    assert.strictEqual(manifest.MAX_TITLE_CHARS, limits.maxTitleChars);
    assert.strictEqual(manifest.MAX_PURPOSE_CHARS, limits.maxPurposeChars);
    assert.strictEqual(manifest.MAX_PRECONDITIONS_CHARS, limits.maxPreconditionsChars);
    assert.strictEqual(manifest.MAX_STEPS_CHARS, limits.maxStepsChars);
    assert.strictEqual(manifest.MAX_EXPECTED_RESULT_CHARS, limits.maxExpectedResultChars);
    assert.strictEqual(manifest.MAX_PATH_CHARS, limits.maxPathChars);
    assert.strictEqual(manifest.MAX_TAG_COUNT, limits.maxTagCount);
    assert.strictEqual(manifest.MAX_TAGS_JOINED_CHARS, limits.maxTagsJoinedChars);
    assert.strictEqual(manifest.MAX_FRAMEWORK_CHARS, limits.maxFrameworkChars);
    assert.strictEqual(manifest.MAX_MESSAGE_CHARS, limits.maxMessageChars);
    assert.strictEqual(manifest.normalizeTestRef('k'.repeat(limits.maxKeyBytes)).length, limits.maxKeyBytes);
    assert.throws(() => manifest.normalizeTestRef('k'.repeat(limits.maxKeyBytes + 1)));
  });

  test('case text sanitization and tag limits follow the shared contract vectors', () => {
    const expandVector = (value) => (value == null
      ? value
      : (typeof value === 'string'
        ? value
        : `${value.before || ''}${value.repeat.repeat(value.count)}${value.then || ''}`));
    const vectors = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'contract', 'manifest-vectors.json'), 'utf8'));
    const { caseText, limits } = vectors;
    for (const entry of caseText.fields) {
      const input = expandVector(entry.input);
      const expected = entry.expect === null ? null : expandVector(entry.expect);
      let actual;
      if (entry.field === 'title') {
        actual = manifest.sanitizeQaSingleLine(input, limits.maxTitleChars);
      } else if (entry.field === 'purpose') {
        actual = manifest.sanitizeQaMultiLine(input, limits.maxPurposeChars);
      } else if (entry.field === 'path') {
        actual = manifest.sanitizePath(input);
      } else {
        throw new Error(`unexpected contract field: ${entry.field}`);
      }
      assert.strictEqual(actual, expected, `${entry.name} (${entry.field})`);
    }
    for (const entry of caseText.tags) {
      assert.deepStrictEqual(manifest.normalizeTags(entry.tags.map(expandVector)), entry.expect.map(expandVector), entry.name);
    }
    for (const entry of caseText.invalidTags) {
      assert.throws(() => manifest.normalizeTags(entry.tags.map(expandVector)), Error, entry.why);
    }
    for (const entry of caseText.invalidTagValues) {
      assert.throws(() => manifest.normalizeTags(entry.tags), /must be a list/, entry.why);
    }
    for (const entry of caseText.priorities) {
      assert.strictEqual(manifest.normalizePriority(entry.input), entry.expect, entry.name);
    }
    for (const entry of caseText.invalidPriorities) {
      assert.throws(() => manifest.normalizePriority(entry.input), Error, entry.why);
    }
    assert.ok(caseText.invalidTagValues.length > 0 && caseText.priorities.length > 0 && caseText.invalidPriorities.length > 0);
  });

  test('the kind map is read at the project root without following a link, and a producer that writes refuses to run without it', () => {
    const declared = manifest.parseTestKindMap('** = UNIT\n');
    assert.strictEqual(declared.resolve(' SEC ', 'src/a.test.js'), 'SEC');
    assert.strictEqual(declared.resolve(null, 'src/a.test.js'), 'UNIT');

    const bare = path.join(tmpRoot, 'no-kind-map');
    fs.mkdirSync(bare, { recursive: true });
    assert.throws(() => manifest.loadTestKindMap(bare), /is missing/);
    fs.mkdirSync(path.join(bare, manifest.TEST_KIND_MAP_FILE));
    assert.throws(() => manifest.loadTestKindMap(bare), /not a regular file/);
    fs.rmdirSync(path.join(bare, manifest.TEST_KIND_MAP_FILE));
    fs.writeFileSync(path.join(bare, manifest.TEST_KIND_MAP_FILE), Buffer.from([0x2a, 0x2a, 0x20, 0x3d, 0x20, 0xff, 0x0a]));
    assert.throws(() => manifest.loadTestKindMap(bare), /UTF-8/);
    fs.writeFileSync(path.join(bare, manifest.TEST_KIND_MAP_FILE), '#'.repeat(65537), 'utf8');
    assert.throws(() => manifest.loadTestKindMap(bare), /larger than/);
    fs.writeFileSync(path.join(bare, manifest.TEST_KIND_MAP_FILE), '** = bad\n', 'utf8');
    assert.throws(() => manifest.loadTestKindMap(bare), /line 1/);
    fs.unlinkSync(path.join(bare, manifest.TEST_KIND_MAP_FILE));

    // A map that is not a regular file (here a directory junction) is refused.
    const elsewhere = kindRoot('kind-map-elsewhere');
    fs.symlinkSync(elsewhere, path.join(bare, manifest.TEST_KIND_MAP_FILE), 'junction');
    assert.throws(() => manifest.loadTestKindMap(bare), /not a regular file/);
    fs.unlinkSync(path.join(bare, manifest.TEST_KIND_MAP_FILE));

    const out = path.join(tmpRoot, 'no-map-out', 'm.ndjson');
    assert.throws(() => new VeridgerJestReporter({ rootDir: bare }, { manifestOut: out, projectRoot: bare }), /is missing/);
    assert.doesNotThrow(() => new VeridgerJestReporter({ rootDir: bare }, { projectRoot: bare }));
    assert.throws(() => nodeReporter.collectNodeTestEvents([], { projectRoot: bare }), /is missing/);
    const src = path.join(bare, 'a.test.js');
    fs.writeFileSync(src, "test('a', () => {});\n", 'utf8');
    assert.throws(() => discover.discoverFiles([src], { projectRoot: bare, framework: 'jest' }), /is missing/);
    assert.ok(!fs.existsSync(out));
  });

  test('a failed Vitest suite or file with no error, a suite name with a ledger ID or " > ", legacy meta, a Jest error without a message, .each rows and a frozen error are each reported as they are', () => {
    const projectRoot = kindRoot('false-green-probes');
    const srcDir = path.join(projectRoot, 'src');
    fs.mkdirSync(srcDir, { recursive: true });

    // Vitest v2: a failed suite and a failed file whose tests all passed are ERRORs; a failed test already says it
    const v2Res = path.join(projectRoot, 'out', 'v2.ndjson');
    const v2 = new VeridgerVitestReporter({ resultsOut: v2Res, projectRoot });
    v2.onInit({ config: { root: projectRoot } });
    v2.onFinished([
      { filepath: path.join(srcDir, 'a.test.js'), result: { state: 'fail', errors: [] }, tasks: [
        { type: 'suite', name: 'S', result: { state: 'fail', errors: [] }, tasks: [
          { type: 'test', name: 't', mode: 'run', result: { state: 'pass', duration: 1 } }] }] },
      { filepath: path.join(srcDir, 'b.test.js'), result: { state: 'fail' }, tasks: [
        { type: 'test', name: 'u', mode: 'run', result: { state: 'pass', duration: 1 } }] },
      { filepath: path.join(srcDir, 'c.test.js'), result: { state: 'fail', errors: [] }, tasks: [
        { type: 'suite', name: 'F', result: { state: 'fail', errors: [] }, tasks: [
          { type: 'test', name: 'broken', mode: 'run', result: { state: 'fail', errors: [] } }] }] }
    ]);
    const v2Rows = new Map(readNdjson(v2Res).slice(1).map((r) => [r.test_ref, r]));
    assert.strictEqual(v2Rows.get('S t').outcome, 'PASS');
    assert.strictEqual(v2Rows.get('S').outcome, 'ERROR');
    assert.strictEqual(v2Rows.get('src/b.test.js').outcome, 'ERROR');
    assert.ok(v2Rows.get('src/b.test.js').message.length > 0);
    assert.strictEqual(v2Rows.get('F broken').outcome, 'ERROR', 'a failure with no error is no failed assertion');
    assert.ok(!v2Rows.has('F') && !v2Rows.has('src/c.test.js'), 'a failed test already reports the failure of its suite');

    // Vitest v3: a nested suite hook is named as static discovery names the suite; a ledger ID in it is masked
    const v3Res = path.join(projectRoot, 'out', 'v3.ndjson');
    const v3 = new VeridgerVitestReporter({ resultsOut: v3Res, projectRoot });
    v3.onInit({ config: { root: projectRoot } });
    const mod = { type: 'module' };
    const outer = { type: 'suite', name: 'Outer', parent: mod, fullName: 'Outer', errors: () => [] };
    const inner = { type: 'suite', name: 'In > ner', parent: outer, fullName: 'Outer > In > ner', errors: () => [{ message: 'nested afterAll boom' }] };
    const marked = { type: 'suite', name: 'fix ACME-I-0001', parent: mod, fullName: 'fix ACME-I-0001', errors: () => [{ message: 'hook' }] };
    v3.onTestRunEnd([{
      relativeModuleId: 'src/v3.test.js',
      children: {
        allTests: () => [{ name: 'passes', parent: inner, options: { mode: 'run' }, meta: () => ({}),
          result: () => ({ state: 'passed' }), diagnostic: () => ({ duration: 1 }) }],
        allSuites: () => [outer, inner, marked]
      }
    }]);
    const v3Rows = new Map(readNdjson(v3Res).slice(1).map((r) => [r.test_ref, r]));
    assert.strictEqual(v3Rows.get('Outer In > ner passes').outcome, 'PASS');
    assert.strictEqual(v3Rows.get('Outer In > ner').outcome, 'ERROR');
    assert.strictEqual(v3Rows.get('fix [id]').outcome, 'ERROR');

    // meta.veridger is checked as veridgerCase checks its metadata
    for (const [veridger, expected] of [[{ key: 'old.ref' }, /old field 'key'/], [{ name: 'old' }, /old field 'name'/],
      [Object.create({ testRef: 'inherited' }), /must be a plain object/]]) {
      const rep = new VeridgerVitestReporter({ manifestOut: path.join(projectRoot, 'out', 'meta.ndjson'), projectRoot });
      rep.onInit({ config: { root: projectRoot } });
      assert.throws(() => rep.onTestRunEnd([{ relativeModuleId: 'src/m.test.js', children: { allTests: () => [
        { name: 't1', parent: mod, options: { mode: 'run' }, meta: () => ({ veridger }), result: () => ({ state: 'passed' }),
          diagnostic: () => ({}) }] } }]), expected);
    }
    const sdkModule = require('./veridger-sdk.js');
    assert.throws(() => sdkModule.veridgerCase(Object.create({ key: 'old.ref' }), () => {}), /must be a plain object/);

    // Jest: a test file error that is an object without a message keeps what it has, never "[object Object]"
    const jRes = path.join(projectRoot, 'out', 'jest.ndjson');
    const jest = new VeridgerJestReporter({ rootDir: projectRoot }, { resultsOut: jRes, projectRoot });
    jest.onRunStart();
    jest.onTestFileResult(null, { testFilePath: path.join(srcDir, 'a.test.js'), testResults: [], testExecError: {} });
    jest.onTestFileResult(null, { testFilePath: path.join(srcDir, 'b.test.js'), testResults: [], testExecError: { code: 'ERR_X' } });
    jest.onTestFileResult(null, { testFilePath: path.join(srcDir, 'c.test.js'), testResults: [], testExecError: 'plain text' });
    jest.onRunComplete();
    const jRows = new Map(readNdjson(jRes).slice(1).map((r) => [r.test_ref, r.message]));
    assert.strictEqual(jRows.get('src/a.test.js'), 'the test file failed without an error message');
    assert.strictEqual(jRows.get('src/b.test.js'), 'ERR_X');
    assert.strictEqual(jRows.get('src/c.test.js'), 'plain text');

    // .each rows fold into their template; a test the source names itself, or a name no template surely made, does not
    const eachFile = path.join(srcDir, 'each.test.js');
    fs.writeFileSync(eachFile, [
      "describe('Suite', () => {",
      "  it.each([['a']])('handles %s', veridgerCase({ kind: 'SEC', tags: ['each'] }, () => {}));",
      "  it('handles critical failure', () => {});",
      "  test.each([{ label: 'x' }])('$label', () => {});",
      "  test('unrelated security check', () => {});",
      "  test('fix ACME-I-0002 later', () => {});",
      "  test('sibling', veridgerCase({ kind: 'SEC', tags: ['sec'] }, () => {}));",
      '});'
    ].join('\n'), 'utf8');
    const meta = discover.loadFileCaseMetadata(eachFile, { projectRoot, framework: 'vitest' });
    assert.strictEqual(meta.get('Suite handles a row').testRef, 'Suite handles %s');
    assert.strictEqual(meta.get('Suite handles critical failure'), undefined);
    assert.strictEqual(meta.get('Suite unrelated security check'), undefined);
    assert.strictEqual(meta.get('Suite anything at all'), undefined, 'a template of placeholders alone names nothing');
    assert.deepStrictEqual(meta.get('Suite sibling').tags, ['sec'], 'a ledger ID in a sibling name never voids the file');

    // a frozen primary error is thrown as it is (never a TypeError of attaching to it); the cleanup failure is said
    const frozen = Object.freeze(new Error('primary-frozen'));
    const origRename = fs.renameSync;
    const origUnlink = fs.unlinkSync;
    const origWrite = process.stderr.write;
    const leftover = [];
    let said = '';
    fs.renameSync = () => { throw frozen; };
    fs.unlinkSync = (p) => { leftover.push(p); throw new Error('cleanup failed'); };
    process.stderr.write = (chunk) => { said += chunk; return true; };
    try {
      assert.throws(() => manifest.writeNdjsonAtomically(path.join(projectRoot, 'out', 'frozen.ndjson'),
        [manifest.formatHeaderLine('test')]), (thrown) => thrown === frozen);
    } finally {
      fs.renameSync = origRename;
      fs.unlinkSync = origUnlink;
      process.stderr.write = origWrite;
      leftover.filter((p) => fs.existsSync(p)).forEach((p) => fs.unlinkSync(p));
    }
    assert.ok(said.includes('cleanup failed'), said);
  });

  test('writeNdjsonAtomically preserves primary errors with non-writable, getter-only, throwing, or falsy values and skips unlink when openSync fails', () => {
    const projectRoot = kindRoot('cleanup-edges');
    const outPath = path.join(projectRoot, 'out', 'edges.ndjson');
    const origOpen = fs.openSync;
    const origRename = fs.renameSync;
    const origUnlink = fs.unlinkSync;
    const origWrite = process.stderr.write;

    const nonWritable = new Error('primary-readonly');
    Object.defineProperty(nonWritable, 'suppressed', { value: undefined, writable: false, configurable: false });
    const getterOnly = new Error('primary-getter');
    Object.defineProperty(getterOnly, 'suppressed', { get: () => undefined, configurable: false });
    const throwingGetter = new Error('primary-throwing-getter');
    Object.defineProperty(throwingGetter, 'suppressed', {
      get: () => { throw new Error('getter-exploded'); },
      configurable: false
    });
    const nullProtoCleanup = Object.assign(Object.create(null), { code: 'EIO' });

    const cases = [
      { primary: nonWritable, cleanup: new Error('unlink-readonly'), expectText: ['unlink-readonly'] },
      { primary: getterOnly, cleanup: new Error('unlink-getter'), expectText: ['unlink-getter'] },
      { primary: throwingGetter, cleanup: new Error('unlink-throwing'), expectText: ['getter-exploded', 'unlink-throwing'] },
      { primary: '', cleanup: new Error('unlink-falsy'), expectText: ['unlink-falsy'] },
      { primary: nonWritable, cleanup: nullProtoCleanup, expectText: ['unformattable error'] }
    ];
    for (const tc of cases) {
      const leftover = [];
      let said = '';
      fs.renameSync = () => { throw tc.primary; };
      fs.unlinkSync = (p) => { leftover.push(p); throw tc.cleanup; };
      process.stderr.write = (chunk) => { said += chunk; return true; };
      try {
        assert.throws(() => manifest.writeNdjsonAtomically(outPath, [manifest.formatHeaderLine('test')]),
          (thrown) => thrown === tc.primary);
      } finally {
        fs.renameSync = origRename;
        fs.unlinkSync = origUnlink;
        process.stderr.write = origWrite;
        leftover.filter((p) => fs.existsSync(p)).forEach((p) => fs.unlinkSync(p));
      }
      for (const expected of tc.expectText) {
        assert.ok(said.includes(expected), `expected stderr to include ${expected}, got: ${said}`);
      }
    }

    // openSync failing with EEXIST must never unlink a file it did not create
    const eexist = Object.assign(new Error('already exists'), { code: 'EEXIST' });
    let unlinkCalls = 0;
    fs.openSync = () => { throw eexist; };
    fs.unlinkSync = () => { unlinkCalls++; };
    try {
      assert.throws(() => manifest.writeNdjsonAtomically(outPath, [manifest.formatHeaderLine('test')]),
        (thrown) => thrown === eexist);
    } finally {
      fs.openSync = origOpen;
      fs.unlinkSync = origUnlink;
    }
    assert.strictEqual(unlinkCalls, 0);
  });

  function runVitestV3Report(projectRoot, prefix, mod) {
    const mOut = path.join(projectRoot, 'out', `${prefix}-m.ndjson`);
    const rOut = path.join(projectRoot, 'out', `${prefix}-r.ndjson`);
    const reporter = new VeridgerVitestReporter({ manifestOut: mOut, resultsOut: rOut });
    reporter.onInit({ config: { root: projectRoot } });
    reporter.onTestRunEnd(Object.freeze([mod]), Object.freeze([]), 'passed');
    return {
      cases: new Map(readNdjson(mOut).slice(1).map((c) => [c.test_ref, c])),
      results: new Map(readNdjson(rOut).slice(1).map((r) => [r.test_ref, r]))
    };
  }

  test('the Vitest 3/4 reporter reads the TestModule, TestSuite and TestCase objects of both versions as static discovery names them', () => {
    const projectRoot = kindRoot('vitest34-api');
    const specFile = path.join(projectRoot, 'src', 'cart.spec.js');
    fs.mkdirSync(path.dirname(specFile), { recursive: true });
    fs.writeFileSync(specFile, [
      "describe('Cart', () => {",
      "  test('adds', veridgerCase({ kind: 'SEC', testRef: 'cart.adds', tags: ['sec'] }, () => {}));",
      "  describe('Totals', () => {",
      "    test('sums > 0', () => {});",
      "    test.skip('rounds', () => {});",
      "    test('crashes', () => {});",
      '  });',
      '});',
      "test('top level', () => {});"
    ].join('\n'), 'utf8');
    const statics = discover.discoverFiles([specFile], { projectRoot, framework: 'vitest' }).map((c) => c.testRef).sort();
    assert.deepStrictEqual(statics, ['Cart Totals crashes', 'Cart Totals rounds', 'Cart Totals sums > 0', 'cart.adds', 'top level']);

    const children = [
      { suite: 'Cart', children: [
        { test: 'adds', state: 'passed' },
        { suite: 'Totals', errors: [{ name: 'Error', message: 'afterAll boom' }], children: [
          { test: 'sums > 0', state: 'passed', retryCount: 1, errors: [{ name: 'AssertionError', message: 'once' }] },
          { test: 'rounds', state: 'skipped', mode: 'skip' },
          { test: 'crashes', state: 'failed', errors: [{ name: 'TypeError', message: 'total is undefined' }] }
        ] }
      ] },
      { test: 'top level', state: 'failed', errors: [{ name: 'AssertionError', message: 'expected 1 to be 2' }] }
    ];
    for (const [version, mod] of [
      ['3', vitestModule({ moduleId: specFile, children })],
      ['4', vitestModule({ moduleId: specFile, relativeModuleId: 'src/cart.spec.js', children })]
    ]) {
      const { cases, results } = runVitestV3Report(projectRoot, `v${version}`, mod);
      assert.deepStrictEqual([...cases.keys()].filter((ref) => ref !== 'Cart Totals').sort(), statics, version);
      assert.strictEqual(cases.get('cart.adds').case_kind, 'SEC', version);
      assert.deepStrictEqual(cases.get('cart.adds').tags, ['sec'], version);
      assert.strictEqual(cases.get('cart.adds').path, 'src/cart.spec.js', version);
      assert.strictEqual(cases.get('Cart Totals rounds').disabled, true, version);
      assert.deepStrictEqual(results.get('Cart Totals sums > 0'), {
        format_version: 2, kind: 'result', test_ref: 'Cart Totals sums > 0', outcome: 'PASS', flaky: true, attempts: 2,
        duration_ms: 1, message: 'once'
      }, version);
      assert.strictEqual(results.get('Cart Totals rounds').outcome, 'SKIP', version);
      assert.strictEqual(results.get('Cart Totals crashes').outcome, 'ERROR', version);
      assert.strictEqual(results.get('top level').outcome, 'FAIL', version);
      assert.strictEqual(results.get('top level').message, 'expected 1 to be 2', version);
      assert.strictEqual(results.get('Cart Totals').outcome, 'ERROR', version);
      assert.strictEqual(results.get('Cart Totals').message, 'afterAll boom', version);
    }
  });

  test('a Vitest 3/4 describe.each fixture with literal " > " aligns with static discovery, merges nested metadata, and preserves worst outcomes', () => {
    const projectRoot = kindRoot('vitest34-describe-each');
    const specFile = path.join(projectRoot, 'src', 'regions.spec.js');
    fs.mkdirSync(path.dirname(specFile), { recursive: true });
    fs.writeFileSync(specFile, [
      "describe('Outer', () => {",
      "  describe.each(['eu', 'us'])('Region %s > edge', () => {",
      "    it.each([1, 2])('ships > %i', veridgerCase({ kind: 'INT', tags: ['regional'] }, () => {}));",
      "    describe('Nested > sub', () => {",
      "      it('routes > ok', veridgerCase({ kind: 'SEC', tags: ['nested'] }, () => {}));",
      '    });',
      '  });',
      '});'
    ].join('\n'), 'utf8');
    const statics = discover.discoverFiles([specFile], { projectRoot, framework: 'vitest' }).map((c) => c.testRef).sort();
    assert.deepStrictEqual(statics, [
      'Outer Region %s > edge Nested > sub routes > ok',
      'Outer Region %s > edge ships > %i'
    ]);

    const children = [
      { suite: 'Outer', children: [
        { suite: 'Region eu > edge', each: true, children: [
          { test: 'ships > 1', each: true, state: 'passed', retryCount: 1,
            errors: [{ name: 'AssertionError', message: 'transient' }],
            meta: { tags: ['runtime'], veridger: { priority: 'P1' } } },
          { test: 'ships > 2', each: true, state: 'failed',
            errors: [{ name: 'AssertionError', message: 'eu row 2 failed' }],
            meta: { tags: ['eu-row'] } },
          { suite: 'Nested > sub', children: [
            { test: 'routes > ok', state: 'passed', retryCount: 1,
              errors: [{ name: 'AssertionError', message: 'flaky route' }] }
          ] }
        ] },
        { suite: 'Region us > edge', each: true, errors: [{ name: 'Error', message: 'us afterAll boom' }], children: [
          { test: 'ships > 1', each: true, state: 'failed',
            errors: [{ name: 'TypeError', message: 'us row 1 crashed' }] },
          { test: 'ships > 2', each: true, state: 'skipped', note: 'skipped row' },
          { suite: 'Nested > sub', children: [
            { test: 'routes > ok', state: 'passed' }
          ] }
        ] }
      ] }
    ];
    for (const [version, mod] of [
      ['3', vitestModule({ moduleId: specFile, children })],
      ['4', vitestModule({ moduleId: specFile, relativeModuleId: 'src/regions.spec.js', children })]
    ]) {
      const { cases, results } = runVitestV3Report(projectRoot, `v${version}-each`, mod);
      assert.deepStrictEqual([...cases.keys()].filter((ref) => ref !== 'Outer Region us > edge').sort(), statics, version);
      const shipsCase = cases.get('Outer Region %s > edge ships > %i');
      assert.strictEqual(shipsCase.case_kind, 'INT', version);
      assert.strictEqual(shipsCase.priority, 'P1', version);
      assert.deepStrictEqual(shipsCase.tags, ['eu-row', 'regional', 'runtime'], version);
      assert.strictEqual(shipsCase.path, 'src/regions.spec.js', version);
      assert.deepStrictEqual(results.get('Outer Region %s > edge ships > %i'), {
        format_version: 2,
        kind: 'result',
        test_ref: 'Outer Region %s > edge ships > %i',
        outcome: 'ERROR',
        attempts: 5,
        duration_ms: 3,
        message: 'us row 1 crashed'
      }, version);
      const routesCase = cases.get('Outer Region %s > edge Nested > sub routes > ok');
      assert.strictEqual(routesCase.case_kind, 'SEC', version);
      assert.deepStrictEqual(routesCase.tags, ['nested'], version);
      assert.deepStrictEqual(results.get('Outer Region %s > edge Nested > sub routes > ok'), {
        format_version: 2,
        kind: 'result',
        test_ref: 'Outer Region %s > edge Nested > sub routes > ok',
        outcome: 'PASS',
        flaky: true,
        attempts: 3,
        duration_ms: 2,
        message: 'flaky route'
      }, version);
      assert.strictEqual(results.get('Outer Region us > edge').outcome, 'ERROR', version);
      assert.strictEqual(results.get('Outer Region us > edge').message, 'us afterAll boom', version);
    }
  });

  test('a Vitest test keeps the tags of its meta and of its meta.veridger object together', () => {
    const projectRoot = kindRoot('vitest-meta-tags');
    const rOut = path.join(projectRoot, 'out', 'm.ndjson');
    const reporter = new VeridgerVitestReporter({ manifestOut: rOut, projectRoot });
    reporter.onInit({ config: { root: projectRoot } });
    reporter.onTestRunEnd([vitestModule({ moduleId: path.join(projectRoot, 'src', 'none.spec.js'), children: [
      { test: 'tagged', state: 'passed', meta: { tags: ['outer'], veridger: { kind: 'E2E', tags: ['inner'] } } }
    ] })]);
    const row = readNdjson(rOut)[1];
    assert.strictEqual(row.case_kind, 'E2E');
    assert.deepStrictEqual(row.tags, ['inner', 'outer']);
  });

  test('the hook failure of a suite whose long name a test already takes keeps the output file and stays within 512 bytes', () => {
    const projectRoot = kindRoot('long-hook-ref');
    const long = 'a'.repeat(510);
    const rOut = path.join(projectRoot, 'out', 'r.ndjson');
    const reporter = new VeridgerVitestReporter({ resultsOut: rOut, projectRoot });
    reporter.onInit({ config: { root: projectRoot } });
    reporter.onFinished([{ filepath: path.join(projectRoot, 'src', 'long.test.js'), mode: 'run', tasks: [
      { type: 'test', name: long, mode: 'run', result: { state: 'pass', duration: 1 } },
      { type: 'suite', name: long, mode: 'run', result: { state: 'fail', errors: [{ message: 'afterAll boom' }] }, tasks: [
        { type: 'test', name: 't', mode: 'run', result: { state: 'pass', duration: 1 } }] }
    ] }]);
    const results = new Map(readNdjson(rOut).slice(1).map((r) => [r.test_ref, r]));
    const hookRef = `${'a'.repeat(507)}#hook`;
    assert.strictEqual(Buffer.byteLength(hookRef, 'utf8'), manifest.MAX_KEY_BYTES);
    assert.strictEqual(results.get(hookRef).outcome, 'ERROR');
    assert.strictEqual(results.get(long).outcome, 'PASS');
    assert.strictEqual(results.get(`${long} t`).outcome, 'PASS');
    // a name cut for the suffix is cut at a whole code point
    assert.strictEqual(manifest.hookTestRef('\u00e9'.repeat(255)), `${'\u00e9'.repeat(253)}#hook`);
    assert.strictEqual(manifest.hookTestRef('Suite'), 'Suite#hook');
  });

  test('the kind map keeps the failure that refused it as the cause of its error', () => {
    const root = path.join(tmpRoot, 'kind-map-causes');
    const map = path.join(root, manifest.TEST_KIND_MAP_FILE);
    fs.mkdirSync(root, { recursive: true });
    assert.throws(() => manifest.loadTestKindMap(root), (e) => /is missing/.test(e.message) && e.cause.code === 'ENOENT');
    fs.mkdirSync(map);
    assert.throws(() => manifest.loadTestKindMap(root), (e) => /not a regular file/.test(e.cause.message));
    fs.rmdirSync(map);
    fs.writeFileSync(map, Buffer.from([0x2a, 0x2a, 0x20, 0x3d, 0x20, 0xff, 0x0a]));
    assert.throws(() => manifest.loadTestKindMap(root), (e) => /UTF-8/.test(e.message) && e.cause instanceof TypeError);
    fs.writeFileSync(map, '** = bad\n', 'utf8');
    assert.throws(() => manifest.loadTestKindMap(root), (e) => /line 1/.test(e.cause.message));
  });

  test('the type declarations of the SDK name every export of the SDK', () => {
    const declarations = fs.readFileSync(path.join(__dirname, 'veridger-sdk.d.ts'), 'utf8');
    const declared = Array.from(declarations.matchAll(/^export declare (?:const|function) (\w+)/gm), (m) => m[1]).sort();
    assert.deepStrictEqual(declared, Object.keys(sdk).sort());
  });

  test('the joined tags are measured in code points, as the server and the Java and Python producers measure them', () => {
    const emoji = '\uD83D\uDE00';
    // 509 code points joined, though 1009 UTF-16 code units: the column of the server counts characters
    const wide = ['a', 'b', 'c', 'd', 'e'].map((letter) => emoji.repeat(100) + letter);
    assert.deepStrictEqual(manifest.normalizeTags(wide), wide);
    const many = [...'0123456789'].map((digit) => 'a'.repeat(99) + digit);
    assert.throws(() => manifest.normalizeTags(many), /joined tags exceed 1000/);
  });

  /** The test references static discovery finds in one source file. */
  function discoveredRefs(projectRoot, name, lines) {
    const file = path.join(projectRoot, 'src', name);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, lines.join('\n'), 'utf8');
    return discover.discoverFiles([file], { projectRoot, framework: 'jest' }).map((c) => c.testRef);
  }

  test('static discovery reads regular expressions, template escapes, type arguments and expression suites as JavaScript does', () => {
    const projectRoot = kindRoot('lexer-edges');
    // a regular expression with a quote inside a template interpolation ends where JavaScript ends it
    assert.deepStrictEqual(discoveredRefs(projectRoot, 'interp.test.js', [
      "const s = `${/'/.test(x)}`; it('after template', () => {});"
    ]), ['after template']);
    // a static template name is its cooked value, as the running test gets it
    assert.deepStrictEqual(discoveredRefs(projectRoot, 'escape.test.js', [
      'it(`case \\u0041`, () => {});',
      'it(`tab\\x41 \\u{42}`, () => {});'
    ]), ['case A', 'tabA B']);
    // TypeScript type arguments between .each and its rows
    assert.deepStrictEqual(discoveredRefs(projectRoot, 'generic.test.ts', [
      'it.each<[number, (n: number) => void]>([[1, () => {}]])(\'row %i\', (n) => {});',
      "test<string>('direct', () => {});"
    ]), ['row %i', 'direct']);
    // the tests of an expression-bodied suite carry the name of the suite
    assert.deepStrictEqual(discoveredRefs(projectRoot, 'arrow.test.js', [
      "describe('Outer', () => it('inner', () => {}));",
      "it('after', () => {});"
    ]), ['Outer inner', 'after']);
    // a '/' after a postfix operator divides; the test on the same line is kept
    assert.deepStrictEqual(discoveredRefs(projectRoot, 'postfix.test.js', [
      "let x = 1; const y = x++ / 2; it('after division', () => {});",
      "let z = 4; const w = z-- / 2 / 1; it('after decrement', () => {});"
    ]), ['after division', 'after decrement']);
    // a '/' after a block or the condition of an if starts a regular expression, whose text is no test
    assert.deepStrictEqual(discoveredRefs(projectRoot, 'block.test.js', [
      'function f() {}',
      "/it('ghost', () => {})/.test(s);",
      "if (ok) /test('ghost two', () => {})/.test(s);",
      "const o = { a: 1 } / 2; it('real', () => {});"
    ]), ['real']);
  });

  test('a JSDoc comment names the purpose of the statement right after it only', () => {
    const projectRoot = kindRoot('doc-attach');
    const file = path.join(projectRoot, 'src', 'doc.test.js');
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, [
      'const a = 1',
      '/** Helper constant documentation */',
      'const helper = 2',
      "it('no doc test', () => {})",
      '/** Documented purpose */',
      "it('doc test', () => {})"
    ].join('\n'), 'utf8');
    const byRef = new Map(discover.discoverFiles([file], { projectRoot, framework: 'jest' }).map((c) => [c.testRef, c.purpose]));
    assert.strictEqual(byRef.get('no doc test'), 'no doc test');
    assert.strictEqual(byRef.get('doc test'), 'Documented purpose');
  });

  test('an object literal is metadata or options only when it is the whole argument', () => {
    const projectRoot = kindRoot('literal-bounds');
    const file = path.join(projectRoot, 'src', 'bounds.test.js');
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, "it('fallback', veridgerCase({ testRef: 'x.ref' } || other, () => {}));\n", 'utf8');
    assert.throws(() => discover.discoverFiles([file], { projectRoot, framework: 'jest' }), /object literal written in the call/);
    fs.writeFileSync(file, "test('kept', { skip: true }.never ? 1 : undefined, () => {});\n", 'utf8');
    assert.strictEqual(discover.discoverFiles([file], { projectRoot, framework: 'node-test' })[0].disabled, false);
    fs.writeFileSync(file, "test('skipped', { skip: true }, () => {});\n", 'utf8');
    assert.strictEqual(discover.discoverFiles([file], { projectRoot, framework: 'node-test' })[0].disabled, true);
    fs.writeFileSync(file, [
      "describe('KeptSuite', { skip: true }.never ? 1 : undefined, () => {",
      "  it('kept child', () => {});",
      "});",
      "describe('KeptSuiteOr', { skip: true } || fallback, () => {",
      "  it('kept or child', () => {});",
      "});",
      "describe('SkippedSuite', { skip: true }, () => {",
      "  it('skipped child', () => {});",
      "});"
    ].join('\n'), 'utf8');
    const suiteCases = new Map(discover.discoverFiles([file], { projectRoot, framework: 'node-test' })
      .map((c) => [c.testRef, c.disabled]));
    assert.strictEqual(suiteCases.get('KeptSuite kept child'), false);
    assert.strictEqual(suiteCases.get('KeptSuiteOr kept or child'), false);
    assert.strictEqual(suiteCases.get('SkippedSuite skipped child'), true);
  });

  test('a row name is matched to a .each title in linear time, even against many placeholders', () => {
    const projectRoot = kindRoot('each-linear');
    const file = path.join(projectRoot, 'src', 'many.test.js');
    fs.mkdirSync(path.dirname(file), { recursive: true });
    const title = `${Array(60).fill('%s').join('-')} end`;
    fs.writeFileSync(file, [
      `it.each([[1]])('${title}', () => {});`,
      "it.each([[1]])('100%% of %s', () => {});"
    ].join('\n'), 'utf8');
    const meta = discover.loadFileCaseMetadata(file, { projectRoot, framework: 'jest' });
    assert.strictEqual(withinCpuTime('matching', 1000, () => meta.get('-'.repeat(400))), undefined,
      'a name without the fixed text names no template');
    assert.strictEqual(meta.get(`${Array(60).fill('v').join('-')} end`).testRef, title);
    assert.strictEqual(meta.get('100% of rows').testRef, '100%% of %s');
    assert.strictEqual(meta.get('100 of rows'), undefined);
    assert.strictEqual(meta.get(`${Array(59).fill('v').join('-')} end`), undefined, 'one separator short');
  });

  test('--files0-from reads NUL-ended paths exactly as written', () => {
    const projectRoot = kindRoot('files0');
    const srcDir = path.join(projectRoot, 'src');
    fs.mkdirSync(srcDir, { recursive: true });
    const names = [' lead space.test.js', 'plain.test.js'];
    const written = [];
    names.forEach((name, index) => {
      fs.writeFileSync(path.join(srcDir, name), `it('case ${index}', () => {});\n`, 'utf8');
      written.push(name);
    });
    // Capability probe: include newline filenames only on file systems that allow them.
    ['line\nbreak.test.js', 'carriage\rreturn.test.js'].forEach((name, offset) => {
      try {
        fs.writeFileSync(path.join(srcDir, name), `it('case ${names.length + offset}', () => {});\n`, 'utf8');
        written.push(name);
      } catch (err) {
        if (err.code !== 'EINVAL' && err.code !== 'ENOENT' && err.code !== 'EPERM') {
          throw err;
        }
      }
    });
    const list = path.join(projectRoot, 'files0.txt');
    fs.writeFileSync(list, `${written.map((name) => `${path.join(srcDir, name)}\0`).join('')}\0`, 'utf8');
    const out = path.join(projectRoot, 'out', 'files0.ndjson');
    assert.strictEqual(discover.runCli([`--out=${out}`, `--root=${projectRoot}`, `--files0-from=${list}`], 'jest'), written.length);
    assert.deepStrictEqual(readNdjson(out).slice(1).map((row) => row.test_ref).sort(),
      written.map((name, index) => `case ${index}`).sort());

    fs.writeFileSync(list, Buffer.from([0x61, 0xff, 0x00]));
    assert.throws(() => discover.runCli([`--out=${out}`, `--root=${projectRoot}`, `--files0-from=${list}`], 'jest'),
      /invalid --files0-from path/);

    // blank or control-only --tool= falls back to the default tool name
    const toolSrc = path.join(srcDir, 'plain.test.js');
    for (const rawTool of ['', '   ', '\u0000\u200B']) {
      const toolOut = path.join(projectRoot, 'out', 'tool-default.ndjson');
      assert.strictEqual(
        discover.runCli([`--out=${toolOut}`, `--root=${projectRoot}`, `--tool=${rawTool}`, toolSrc], 'jest'),
        1
      );
      assert.strictEqual(readNdjson(toolOut)[0].tool, 'veridger-jest-discover');
    }
  });

  test('a kind map glob with any number of stars is matched in polynomial time and as its definition says', () => {
    const inTime = (what, action) => withinCpuTime(what, 1000, action);
    for (const count of [14, 40, 400]) {
      const deepPath = `${Array(count).fill('a').join('/')}/end.js`;
      inTime(`${count} times '**'`, () => {
        const stars = Array(count).fill('**').join('/');
        assert.strictEqual(manifest.parseTestKindMap(`${stars}/x = INT\n`).kindOf(deepPath), 'UNIT');
        assert.strictEqual(manifest.parseTestKindMap(`${stars}/end.js = INT\n`).kindOf(deepPath), 'INT');
        const between = Array(count).fill('**/a').join('/');
        assert.strictEqual(manifest.parseTestKindMap(`${between}/x = INT\n`).kindOf(deepPath), 'UNIT');
        assert.strictEqual(manifest.parseTestKindMap(`${'*a'.repeat(count)}*b = INT\n`).kindOf('a'.repeat(count * 4)), 'UNIT');
      });
    }

    // every short pattern against every short path, next to the definition written down as it reads
    const matches = (pattern, parts) => {
      if (pattern.length === 0) {
        return parts.length === 0;
      }
      if (pattern[0] === '**') {
        return matches(pattern.slice(1), parts) || (parts.length > 0 && matches(pattern, parts.slice(1)));
      }
      return parts.length > 0 && (pattern[0] === '*' || pattern[0] === parts[0]) && matches(pattern.slice(1), parts.slice(1));
    };
    const words = (letters, max) => (max === 0 ? [[]] : [[], ...letters.flatMap((l) => words(letters, max - 1).map((w) => [l, ...w]))]);
    let compared = 0;
    for (const pattern of words(['**', '*', 'a', 'b'], 4).filter((w) => w.length > 0)) {
      const kinds = manifest.parseTestKindMap(`${pattern.join('/')} = INT\n`);
      for (const parts of words(['a', 'b'], 4).filter((w) => w.length > 0)) {
        assert.strictEqual(kinds.kindOf(parts.join('/')), matches(pattern, parts) ? 'INT' : 'UNIT', `${pattern.join('/')} on ${parts.join('/')}`);
        compared++;
      }
    }
    assert.strictEqual(compared, 340 * 30);
  });

  test('a path is checked as it is given: white space at an edge, a drive-relative path and a step out are refused before anything resolves them', () => {
    assertRefusals([
      [' out.ndjson', /white space/], ['out.ndjson ', /white space/], ['out.ndjson\n', /white space/], ['\tout.ndjson', /white space/],
      [`${path.join(tmpRoot, 'out.ndjson')}\r\n`, /white space/], ['a\u202Eb.ndjson', /direction of text/],
      ['CLOCK$', /reserved device name/], ['nul .txt', /reserved device name/]
    ], (given) => manifest.validateOutputPath(given));
    const projectRoot = kindRoot('guarded-root');
    const outside = kindRoot('guarded-outside');
    fs.writeFileSync(path.join(outside, 'meta_secret.test.js'), "test('LEAKED', veridgerCase({ testRef: 'leaked.ref' }, () => {}));\n", 'utf8');
    fs.writeFileSync(path.join(projectRoot, 'plain.txt'), 'x', 'utf8');
    const drive = /^[A-Za-z]:/.test(tmpRoot) ? tmpRoot.slice(0, 2) : 'D:';
    assertRefusals([
      [`${drive}..\\guarded-outside\\meta_secret.test.js`, /drive-relative/], [`${drive}meta_secret.test.js`, /drive-relative/],
      ['\\\\host\\share\\a.test.js', /UNC and device/], ['//host/share/a.test.js', /UNC and device/], ['\\??\\C:\\a.test.js', /UNC and device/],
      ['a.test.js:stream', /alternate data streams/], ['NUL.test.js', /reserved device name/], [' a.test.js', /white space/],
      ['../guarded-outside/meta_secret.test.js', /leaves the project root/], ['..', /leaves the project root/],
      [`plain.txt${path.sep}..${path.sep}a.test.js`, /step back over a file/]
    ], (given) => discover.loadFileCaseMetadata(given, { projectRoot }));

    // a folder whose name starts with two dots is a folder like any other: it is no step out, and its path is kept
    const dotted = path.join(projectRoot, '..dir', 'a.test.js');
    fs.mkdirSync(path.dirname(dotted), { recursive: true });
    fs.writeFileSync(dotted, "test('kept', veridgerCase({ testRef: 'dotted.ref' }, () => {}));\n", 'utf8');
    assert.strictEqual(discover.loadFileCaseMetadata('..dir/a.test.js', { projectRoot }).get('kept').testRef, 'dotted.ref');
    assert.strictEqual(manifest.sanitizePath(dotted, projectRoot), '..dir/a.test.js');
    assert.strictEqual(manifest.sanitizePath(path.join(outside, 'meta_secret.test.js'), projectRoot), 'meta_secret.test.js');

    // the project root itself may be no link, else the kind map would be read from wherever it leads
    const linkedRoot = path.join(tmpRoot, 'guarded-link');
    linkFolder(projectRoot, linkedRoot);
    assert.throws(() => manifest.loadTestKindMap(linkedRoot), /symlink or junction/);
    assert.throws(() => manifest.loadTestKindMap(` ${projectRoot}`), /white space/);
    assert.strictEqual(manifest.loadTestKindMap(projectRoot).kindOf('a.js'), 'UNIT');
  });

  test('a folder swapped for a link after the paths were checked never gives a file from outside', () => {
    const outside = path.join(tmpRoot, 'swap-outside');
    fs.mkdirSync(outside, { recursive: true });
    fs.writeFileSync(path.join(outside, 't.test.js'), "test('LEAKED_SECRET', () => {});\n", 'utf8');
    const swapped = (name) => {
      const projectRoot = kindRoot(name);
      for (const folder of ['a', 'sub']) {
        fs.mkdirSync(path.join(projectRoot, folder));
        fs.writeFileSync(path.join(projectRoot, folder, 't.test.js'), `test('${folder} case', () => {});\n`, 'utf8');
      }
      const swap = () => {
        fs.renameSync(path.join(projectRoot, 'sub'), path.join(projectRoot, 'aside'));
        linkFolder(outside, path.join(projectRoot, 'sub'));
      };
      return { projectRoot, inputs: [path.join(projectRoot, 'a'), path.join(projectRoot, 'sub')], swap };
    };
    // `folder` is the one whose file is about to be opened when the other folder is swapped
    for (const [name, folder] of [['swap-between-files', 'a'], ['swap-at-open', 'sub']]) {
      const { projectRoot, inputs, swap } = swapped(name);
      let done = false;
      withFs('openSync', (open) => (file, ...rest) => {
        if (!done && file === path.join(projectRoot, folder, 't.test.js')) {
          done = true;
          swap();
        }
        return open(file, ...rest);
      }, () => {
        assert.throws(() => discover.discoverFiles(inputs, { projectRoot, framework: 'jest' }), /symlink or junction|changed while it was read/, name);
      });
      assert.strictEqual(done, true, `${name}: the folder was swapped`);
    }
  });

  test('a failed close or a broken error stream never replaces the error that came first', () => {
    const file = path.join(tmpRoot, 'close-mask.txt');
    fs.writeFileSync(file, 'abc', 'utf8');
    const closeFailure = new Error('close failed');
    const failingClose = (close) => (fd) => {
      close(fd);
      throw closeFailure;
    };
    withFs('closeSync', failingClose, () => {
      const readFailure = new Error('read failed');
      withFs('readSync', () => () => { throw readFailure; }, () => {
        assert.throws(() => manifest.readPlainFileSync(file, 10),
          (thrown) => thrown === readFailure && thrown.suppressed.includes(closeFailure));
      });
      assert.throws(() => manifest.readPlainFileSync(file, 10), (thrown) => thrown === closeFailure);
    });

    const frozen = Object.freeze(new Error('primary-frozen'));
    const guarded = Object.defineProperty(new Error('primary-guarded'), 'suppressed', { get() { throw new Error('unreadable'); }, set() {} });
    const originalWrite = process.stderr.write;
    process.stderr.write = () => { throw new Error('stderr is gone'); };
    try {
      for (const primary of [frozen, guarded]) {
        withFs('renameSync', () => () => { throw primary; }, () => withFs('unlinkSync', (unlink) => (target) => {
          unlink(target);
          throw new Error('cleanup failed');
        }, () => {
          assert.throws(() => manifest.writeNdjsonAtomically(path.join(tmpRoot, 'broken-stderr', 'o.ndjson'), ['{}']),
            (thrown) => thrown === primary);
        }));
      }
      assert.strictEqual(manifest.normalizeDerivedTestRef('fix ACME-I-0001'), 'fix [id]');
    } finally {
      process.stderr.write = originalWrite;
    }
  });

  test('a name that no test_ref could hold as it is still names its test, the same in discovery and in a run', () => {
    const long = `${'\u00e9'.repeat(300)} end`;
    const longRef = manifest.normalizeDerivedTestRef(long);
    assert.ok(Buffer.byteLength(longRef, 'utf8') <= manifest.MAX_KEY_BYTES);
    assert.match(longRef, /^\u00e9{240,}~[0-9a-f]{16}$/);
    assert.notStrictEqual(longRef, manifest.normalizeDerivedTestRef(`${long}!`), 'two long names stay two');
    assert.strictEqual(manifest.normalizeDerivedTestRef('k'.repeat(512)), 'k'.repeat(512));
    assert.strictEqual(manifest.normalizeDerivedTestRef('a\tb\nc\u202e'), 'a b c');
    assert.strictEqual(manifest.normalizeDerivedTestRef('\u3164 '), '(unnamed test)');
    assert.throws(() => manifest.normalizeTestRef('k'.repeat(513)), /exceeds 512/, 'a declared test_ref is never changed');

    const projectRoot = kindRoot('odd-names');
    const file = path.join(projectRoot, 'src', 'odd.test.js');
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, `test('${long}', () => {});\ntest('tab\\there', () => {});\ntest('plain', () => {});\n`, 'utf8');
    const statics = discover.discoverFiles([file], { projectRoot, framework: 'jest' }).map((c) => c.testRef);
    const out = path.join(projectRoot, 'out', 'r.ndjson');
    const reporter = new VeridgerJestReporter({ rootDir: projectRoot }, { resultsOut: out, projectRoot });
    reporter.onRunStart();
    reporter.onTestFileResult(null, { testFilePath: file, testResults: [long, 'tab\there', 'plain']
      .map((title) => ({ fullName: title, title, ancestorTitles: [], status: 'passed', failureMessages: [] })) });
    reporter.onRunComplete();
    assert.deepStrictEqual(readNdjson(out).slice(1).map((r) => r.test_ref), statics);
    assert.deepStrictEqual(statics, [longRef, 'tab here', 'plain']);
  });

  test('a slash is a division or a regular expression by the grammar around it, never by the one token before it', () => {
    // each probe holds a quote in what must be a division, or a test in what must be a regular expression
    const divisions = [
      'const a = obj.return / 2, b = "/";', 'const a = obj.in / 2, b = "/";', 'const a = obj.for(1) / 2, b = "/";',
      'const a = obj?.typeof / 2, b = "/";', 'const a = this.#case / 2, b = "/";', 'const a = obj.if(1) / 2, b = "/";',
      'const a = { while(x) { return 1; }, return: 2 }.return / 2, b = "/";', 'const a = { v: 1 } / 2, b = "/";',
      'const a = function () {} / 2, b = "/";', 'const a = class { in() {} } / 2, b = "/";', 'const a = x++ / 2, b = "/";',
      'const a = x! / 2, b = "/";', 'const a = \uC774\uB984 / 2, b = "/";', 'const a = `${{ v: 1 } / 2}` + "/";',
      'const a = b ? { v: 1 } / 2 : 3, c = "/";', 'const a = async function () {} / 2, b = "/";',
      'const a = [1].length / 2, b = "/";', 'switch (1) { case { v: 1 } / 2: break; }; const b = "/";',
      'const a = (b) / 2, c = "/";', 'const of = 4, a = of / 2, b = "/";'
    ];
    const literal = '/test("GHOST", () => {})/';
    const regexes = [
      `lbl: { run(); } ${literal}.test(x);`, `switch (y) { case x: { run(); } ${literal}.test(x); }`,
      `switch (y) { case a ? b : c: { run(); } ${literal}.test(x); }`, `switch (y) { default: { run(); } ${literal}.test(x); }`,
      `function f() {} ${literal}.test(x);`, `class C { return() {} } ${literal}.test(x);`, `if (y) ${literal}.test(x);`,
      `for (const r of ${literal}.source) {}`, `const f = () => { run(); }\n${literal}.test(x);`, `const a = [...${literal}.source];`,
      `export default function () {} ${literal}.test(x);`, `const a = b ? ${literal} : c;`, `try { run(); } finally { run(); } ${literal}.test(x);`,
      `const a = { r: ${literal} };`, `a\nlbl: { run(); } ${literal}.test(x);`, `do ${literal}.test(x); while (y) ${literal}.test(x);`,
      `function g(): Promise<void> { run(); } ${literal}.test(x);`, `function h() { return\n{ run(); } ${literal}.test(x); }`
    ];
    divisions.forEach((line, index) => {
      assert.deepStrictEqual(refsOfSource(`division-${index}`, `${line}\ntest('real', () => {});\n`).map((c) => c.testRef), ['real'], line);
    });
    regexes.forEach((line, index) => {
      assert.deepStrictEqual(refsOfSource(`regex-${index}`, `${line}\ntest('real', () => {});\n`).map((c) => c.testRef), ['real'], line);
    });
    // the text between the tags of JSX is no code, whatever it looks like; type parameters are no JSX
    const [license, ...elements] = fs.readFileSync(path.join(__dirname, 'test_jsx_samples.txt'), 'utf8').trimEnd().split(/\r?\n\r?\n/);
    assert.match(license, /^SPDX-License-Identifier: /, 'the first block is the license and no sample');
    assert.strictEqual(elements.length, 9);
    elements.forEach((element, index) => {
      for (const fileName of ['probe.test.tsx', 'probe.test.jsx']) {
        assert.deepStrictEqual(refsOfSource(`jsx-${index}`, `test('renders', () => { render(${element}); });\ntest('next', () => {});\n`,
          'jest', fileName).map((c) => c.testRef), ['renders', 'next'], element);
      }
    });
    for (const [fileName, line] of [['probe.test.tsx', 'const f = <T,>(x: T) => "/";'], ['probe.test.tsx', 'const f = <T extends U>(x: T) => "/";'],
      ['probe.test.tsx', 'let f: <T>(x: T) => T;'], ['probe.test.ts', 'const a = <p>b;'], ['probe.test.js', 'const a = b < c, d = "/";']]) {
      assert.deepStrictEqual(refsOfSource('no-jsx', `${line}\ntest('real', () => {});\n`, 'jest', fileName).map((c) => c.testRef), ['real'], line);
    }
    // an element that never ends is read a bounded number of times
    const unclosed = `test('real', () => {});\n${'a = <b c={'.repeat(20)}\n${'a = <b;'.repeat(50000)}`;
    withinCpuTime('reading unclosed elements', 5000, () => refsOfSource('unclosed', unclosed, 'jest', 'probe.test.tsx'));
    assert.deepStrictEqual(refsOfSource('code-points', [
      "test('\\u{0000041}', () => {});", "test('\\u{00000000000000000000042}', () => {});", "test(`\\u{1F600}`, () => {});"
    ].join('\n')).map((c) => c.testRef), ['A', 'B', '\u{1F600}']);
  });

  test('every way to write the metadata is read or refused, never passed over', () => {
    const metaOf = (call) => refsOfSource('meta-forms', `test('t', ${call});\n`)[0];
    for (const call of [
      "(veridgerCase({ testRef: 'read.ref' }, () => {}))", "((sdk.veridgerCase(({ testRef: ('read.ref') }), (() => {}))))",
      "veridgerCase({ 'testRef': 'read.ref' }, () => {})", "a.b.veridgerCase({ testRef: 'read.ref' }, () => {})",
      "veridgerCase<Fn>({ testRef: 'read.ref' }, () => {}) as Fn"
    ]) {
      assert.strictEqual(metaOf(call).testRef, 'read.ref', call);
    }
    assertRefusals([
      ["(veridgerCase({ key: 'old.ref' }, () => {}))", /old field 'key'/], ["veridgerCase(({ name: 'old' }), () => {})", /old field 'name'/],
      ["veridgerCase({ 123: 'bad' }, () => {})", /unknown metadata field '123'/], ["veridgerCase({ 1_0n: 'bad' }, () => {})", /unknown metadata field '10'/],
      ["veridgerCase({ 'key'() {} }, () => {})", /old field 'key'/], ["veridgerCase({ 'bogus'() {} }, () => {})", /unknown metadata field 'bogus'/],
      ["veridgerCase({ 'testRef'() {} }, () => {})", /'testRef' must be written as a key/], ["veridgerCase({ testRef() {} }, () => {})", /'testRef' must be written as a key/],
      ["veridgerCase({ get key() { return 'x'; } }, () => {})", /unknown metadata field 'get'/], ["veridgerCase({ async key() {} }, () => {})", /unknown metadata field 'async'/],
      ["veridgerCase({ *key() {} }, () => {})", /must be a key with a string literal value/], ["veridgerCase({ __proto__: { key: 'x' } }, () => {})", /unknown metadata field '__proto__'/],
      ["wrap(veridgerCase({ testRef: 'lost' }, () => {}))", /must be the whole argument/], ["on ? veridgerCase({ testRef: 'lost' }, f) : f", /must be the whole argument/],
      ["veridgerCase({ tags: ['a', ''] }, () => {})", /must not be blank/], ["veridgerCase({ tags: ['a', , 'b'] }, () => {})", /string literals only/],
      ["veridgerCase({ priority: 'P9' }, () => {})", /invalid priority/], ["veridgerCase({ testRef: '\\tx' }, () => {})", /control or format/]
    ], metaOf);
  });

  test('the options object marks a test as its runner does', () => {
    const disabled = (options, framework) => refsOfSource('option-forms', `test('t', ${options}, () => {});\n`, framework)[0].disabled;
    for (const [options, nodeTest, others] of [
      ['{ skip: 1 }', true, true], ['({ skip: true })', true, true], ["{ 'todo': 'later' }", true, true], ['{ skip: !0 }', true, true],
      ['{ skip: 0 }', true, false], ['{ todo: null }', true, false], ['{ skip: false }', false, false], ['{ skip: undefined }', false, false],
      ["{ skip: '' }", false, false], ['{ skip: isCi() }', false, false], ['{ nested: { skip: true } }', false, false]
    ]) {
      assert.strictEqual(disabled(options, 'node-test'), nodeTest, `node:test ${options}`);
      assert.strictEqual(disabled(options, 'vitest'), others, `vitest ${options}`);
    }
    // what node:test itself says of the same options
    const file = path.join(kindRoot('node-marks'), 'marks.js');
    const given = ['{ skip: 1 }', '{ skip: 0 }', '{ todo: null }', '{ skip: false }', '{ skip: undefined }', "{ skip: '' }"];
    fs.writeFileSync(file, `const test = require('node:test');\n${given.map((o, i) => `test('t${i}', ${o}, () => {});`).join('\n')}\n`, 'utf8');
    const run = childProcess.spawnSync(process.execPath,
      [`--test-reporter=${url.pathToFileURL(path.join(__dirname, 'veridger-node-reporter.js')).href}`, '--test-reporter-destination=stdout', file], {
        cwd: path.dirname(file), encoding: 'utf8',
        env: { ...process.env, NODE_TEST_CONTEXT: undefined, VERIDGER_PROJECT_ROOT: path.dirname(file), VERIDGER_MANIFEST_OUT: path.join(path.dirname(file), 'out', 'm.ndjson') }
      });
    assert.strictEqual(run.status, 0, run.stderr);
    assert.deepStrictEqual(readNdjson(path.join(path.dirname(file), 'out', 'm.ndjson')).slice(1).map((c) => c.disabled === true),
      given.map((o) => disabled(o, 'node-test')));
  });

  test('one tag given as a text is that tag in every adapter, and wrong metadata is refused also when only results are written', () => {
    assert.deepStrictEqual(sdk.getVeridgerCaseMeta(sdk.veridgerCase({ tags: 'solo' }, () => {}))?.tags, ['solo']);
    assert.throws(() => sdk.veridgerCase({ tags: 5 }, () => {}), /must be a list/);

    const projectRoot = kindRoot('tag-forms');
    const v3Tags = (meta) => runVitestV3Report(projectRoot, 'tags', vitestModule({
      moduleId: path.join(projectRoot, 'none.spec.js'), children: [{ test: 't', state: 'passed', meta }] })).cases.get('t').tags;
    assert.deepStrictEqual(v3Tags({ tags: 'solo' }), ['solo']);
    assert.deepStrictEqual(v3Tags({ veridger: { tags: 'solo' }, tags: ['b', 'a'] }), ['a', 'b', 'solo']);
    assert.throws(() => v3Tags({ tags: { a: true } }), /must be a list/);

    const resultsOnly = (meta) => {
      const reporter = new VeridgerVitestReporter({ resultsOut: path.join(projectRoot, 'out', 'only.ndjson'), projectRoot });
      reporter.onInit({ config: { root: projectRoot } });
      reporter.onFinished([{ filepath: path.join(projectRoot, 'none.spec.js'), tasks: [
        { type: 'test', name: 't', mode: 'run', meta, result: { state: 'pass' } }] }], []);
    };
    for (const [veridger, expected] of [[{ priority: 'P9' }, /invalid priority/], [{ kind: 'sec' }, /invalid case_kind/],
      [{ testRef: 'ACME-I-0001' }, /ledger ID/], [{ tags: ['a,b'] }, /comma/]]) {
      assert.throws(() => resultsOnly({ veridger }), expected);
    }
    assert.doesNotThrow(() => resultsOnly({ veridger: { priority: 'P1' }, title: { of: 'the project' } }));

    const jestCase = (tags) => {
      const out = path.join(projectRoot, 'out', 'jest-tags.ndjson');
      const reporter = new VeridgerJestReporter({ rootDir: projectRoot }, { manifestOut: out, projectRoot });
      reporter.onRunStart();
      reporter.onTestFileResult(null, { testFilePath: path.join(projectRoot, 'none.test.js'), testResults: [
        { fullName: 't', title: 't', ancestorTitles: [], status: 'passed', failureMessages: [], tags }] });
      reporter.onRunComplete();
      return readNdjson(out)[1].tags;
    };
    assert.deepStrictEqual(jestCase('solo'), ['solo']);
    assert.deepStrictEqual(jestCase(['b', 'a', 'b']), ['a', 'b']);
    assert.throws(() => jestCase(['a,b']), /comma/);
  });

  test('a Vitest module, suite or run that failed outside its tests is an ERROR, with or without an error of its own', () => {
    const projectRoot = kindRoot('vitest-states');
    const moduleId = path.join(projectRoot, 'src', 's.spec.js');
    const outcomes = (spec, unhandled, reason) => {
      const out = path.join(projectRoot, 'out', 'states.ndjson');
      const reporter = new VeridgerVitestReporter({ resultsOut: out, projectRoot });
      reporter.onInit({ config: { root: projectRoot } });
      reporter.onTestRunEnd(spec === null ? [] : [vitestModule({ moduleId, relativeModuleId: 'src/s.spec.js', ...spec })], unhandled || [], reason);
      return readNdjson(out).slice(1).map((r) => [r.test_ref, r.outcome, r.message]);
    };
    const passing = { test: 't', state: 'passed' };
    const silent = 'failed without an error (a hook, the setup or the module itself)';
    assert.deepStrictEqual(outcomes({ state: 'failed', children: [passing] }),
      [['t', 'PASS', undefined], ['src/s.spec.js', 'ERROR', silent]]);
    assert.deepStrictEqual(outcomes({ state: 'failed', children: [{ suite: 'S', state: 'failed', children: [{ suite: 'In', state: 'failed', children: [passing] }] }] }),
      [['S In t', 'PASS', undefined], ['S In', 'ERROR', silent]], 'only the innermost failed suite is not explained by another');
    assert.deepStrictEqual(outcomes({ state: 'failed', children: [{ suite: 'S', state: 'failed', children: [{ test: 't', state: 'failed', errors: [{ message: 'no' }] }] }] }),
      [['S t', 'FAIL', 'no']], 'a failed test explains its suite and its module');
    assert.deepStrictEqual(outcomes({ state: 'failed', children: [] }), [['src/s.spec.js', 'ERROR', silent]]);
    assert.deepStrictEqual(outcomes({ state: 'passed', children: [passing] }, [new Error('unhandled boom')], 'passed'),
      [['t', 'PASS', undefined], ['vitest-run-error', 'ERROR', 'unhandled boom']]);
    assert.deepStrictEqual(outcomes(null, [], 'failed'), [['vitest-run-error', 'ERROR', silent]], 'a failed run without a test');
    assert.deepStrictEqual(outcomes({ state: 'passed', children: [passing] }, [], 'passed'), [['t', 'PASS', undefined]]);
    for (const error of [{}, { cause: 'x' }, null, undefined]) {
      const [, [, outcome, message]] = outcomes({ children: [passing], errors: [error] });
      assert.strictEqual(outcome, 'ERROR');
      assert.ok(message.length > 0 && !message.includes('[object'), message);
    }

    const v2 = (errors) => {
      const out = path.join(projectRoot, 'out', 'v2-errors.ndjson');
      const reporter = new VeridgerVitestReporter({ resultsOut: out, projectRoot });
      reporter.onInit({ config: { root: projectRoot } });
      reporter.onFinished([{ filepath: moduleId, tasks: [{ type: 'test', name: 't', mode: 'run', result: { state: 'pass' } }] }], errors);
      return readNdjson(out).slice(1).map((r) => [r.test_ref, r.outcome]);
    };
    assert.deepStrictEqual(v2([{ message: 'unhandled' }]), [['t', 'PASS'], ['vitest-run-error', 'ERROR']]);
    assert.deepStrictEqual(v2([]), [['t', 'PASS']]);
  });

  test('a Jest file that only its failureMessage calls failed is an ERROR, and no message is ever "[object Object]"', () => {
    const projectRoot = kindRoot('jest-file-failure');
    const rows = (testResult) => {
      const out = path.join(projectRoot, 'out', 'r.ndjson');
      const reporter = new VeridgerJestReporter({ rootDir: projectRoot }, { resultsOut: out, projectRoot });
      reporter.onRunStart();
      reporter.onTestFileResult(null, { testFilePath: path.join(projectRoot, 'a.test.js'), ...testResult });
      reporter.onRunComplete();
      return readNdjson(out).slice(1).map((r) => [r.test_ref, r.outcome, r.message]);
    };
    const assertion = (status, failureMessages) => ({ fullName: 't', title: 't', ancestorTitles: [], status, failureMessages });
    assert.deepStrictEqual(rows({ testResults: [assertion('passed', [])], failureMessage: 'open handle' }),
      [['t', 'PASS', undefined], ['a.test.js', 'ERROR', 'open handle']]);
    assert.deepStrictEqual(rows({ testResults: [assertion('failed', ['no'])], failureMessage: 't: no' }), [['t', 'FAIL', 'no']]);
    assert.deepStrictEqual(rows({ testResults: [], testExecError: {}, failureMessage: 'suite failed to run' }),
      [['a.test.js', 'ERROR', 'suite failed to run']]);
    assert.deepStrictEqual(rows({ testResults: [assertion('failed', [{ message: 'from an object' }])] }), [['t', 'FAIL', 'from an object']]);
  });

  test('the sources of the contract vectors get, from discovery and from every reporter, the test_ref and the case_kind the contract names', () => {
    const vectors = JSON.parse(fs.readFileSync(path.join(__dirname, '..', 'contract', 'manifest-vectors.json'), 'utf8'));
    const { js, kindMap } = vectors.testRefs;
    const named = (cases) => cases.map((c) => ({ testRef: c.test_ref || c.testRef, kind: c.case_kind || c.caseKind }));
    js.forEach((entry, index) => {
      const projectRoot = kindRoot(`vector-${index}`, kindMap);
      const file = path.join(projectRoot, entry.path);
      fs.mkdirSync(path.dirname(file), { recursive: true });
      fs.writeFileSync(file, entry.source, 'utf8');
      fs.writeFileSync(path.join(path.dirname(file), 'veridger-sdk.js'),
        `module.exports = require(${JSON.stringify(path.join(__dirname, 'veridger-sdk.js'))});\n`, 'utf8');
      assert.deepStrictEqual(named(discover.discoverFiles([file], { projectRoot })), entry.cases, entry.name);

      const ran = runWithGlobals(file);
      const out = (name) => path.join(projectRoot, 'out', `${name}.ndjson`);
      const jest = new VeridgerJestReporter({ rootDir: projectRoot }, { manifestOut: out('jest'), projectRoot });
      jest.onRunStart();
      jest.onTestFileResult(null, { testFilePath: file, testResults: ran.map(({ suites, title }) => ({
        fullName: [...suites, title].join(' '), ancestorTitles: suites, title, status: 'passed', failureMessages: [] })) });
      jest.onRunComplete();
      assert.deepStrictEqual(named(readNdjson(out('jest')).slice(1)), entry.cases, `jest: ${entry.name}`);

      const vitest = new VeridgerVitestReporter({ manifestOut: out('vitest'), projectRoot });
      vitest.onInit({ config: { root: projectRoot } });
      vitest.onTestRunEnd([vitestModule({ moduleId: file, children: ran.map(({ suites, title }) => suites
        .reduceRight((child, suite) => ({ suite, children: [child] }), { test: title, state: 'passed' })) })], [], 'passed');
      assert.deepStrictEqual(named(readNdjson(out('vitest')).slice(1)), entry.cases, `vitest: ${entry.name}`);

      const events = ran.flatMap(({ suites, title }) => [
        ...[...suites, title].map((name, nesting) => ({ type: 'test:start', data: { name, nesting, file } })),
        { type: 'test:pass', data: { name: title, nesting: suites.length, file, details: {} } }]);
      assert.deepStrictEqual(named(nodeReporter.collectNodeTestEvents(events, { projectRoot }).cases), entry.cases, `node: ${entry.name}`);
    });
    assert.ok(js.length > 0);
  });

  test('a placeholder that a percent sign escapes is fixed text of a .each title', () => {
    const projectRoot = kindRoot('escaped-placeholder');
    const file = path.join(projectRoot, 'e.test.js');
    fs.writeFileSync(file, "it.each([[1]])('%%s%s', () => {});\nit.each([[1]])('%s%s', () => {});\n", 'utf8');
    const meta = discover.loadFileCaseMetadata(file, { projectRoot, framework: 'jest' });
    assert.strictEqual(meta.get('%s1').testRef, '%%s%s');
    assert.strictEqual(meta.get('11'), undefined, 'a template of placeholders alone names nothing');
    // of two templates that make the same name, the one with more fixed text is meant: '%%s' counts two characters, '%%' one
    fs.writeFileSync(file, "it.each([[1]])('%%%s', () => {});\nit.each([[1]])('%%s%s', () => {});\n", 'utf8');
    assert.strictEqual(discover.loadFileCaseMetadata(file, { projectRoot, framework: 'jest' }).get('%s1').testRef, '%%s%s');
  });

  process.stdout.write(`ALL ${passed} JS ADAPTER TESTS PASSED\n`);
} finally {
  fs.rmSync(tmpRoot, { recursive: true, force: true });
}
