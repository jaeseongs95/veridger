// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const assert = require('assert');
const fs = require('fs');
const os = require('os');
const path = require('path');

const manifest = require('./veridger-manifest.js');
const VeridgerJestReporter = require('./veridger-jest-reporter.js');
const VeridgerVitestReporter = require('./veridger-vitest-reporter.js');
const discover = require('./veridger-js-discover.js');
const sdk = require('./veridger-sdk.js');
const nodeReporter = require('./veridger-node-reporter.js');

const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'veridger-js-adapter-test-'));
let passed = 0;

function test(name, fn) {
  fn();
  passed++;
  process.stdout.write(`PASS: ${name}\n`);
}

function readNdjson(filePath) {
  const raw = fs.readFileSync(filePath, 'utf8');
  assert.strictEqual(raw.endsWith('\n'), true, 'NDJSON must end with LF');
  assert.strictEqual(raw.includes('\r\n'), false, 'NDJSON must use LF only');
  return raw.trim().split('\n').map((line) => JSON.parse(line));
}

try {
  test('manifest normalizes NFC, enforces 512 bytes, rejects control/bidi chars and ledger IDs', () => {
    assert.strictEqual(manifest.normalizeKey('  cafe\u0301 totals  '), 'caf\u00e9 totals');
    assert.strictEqual(manifest.normalizeKey('a'.repeat(512)).length, 512);
    assert.throws(() => manifest.normalizeKey('a'.repeat(513)));
    assert.throws(() => manifest.normalizeKey('\u00e9'.repeat(257)));
    assert.throws(() => manifest.normalizeKey('   '));
    assert.throws(() => manifest.normalizeKey('bad\u202ebidi'));
    assert.throws(() => manifest.normalizeKey('Cart ACME-T-0001 works'));
    assert.strictEqual(manifest.maskLedgerIds('see ACME-I-0042 and STUDIO-ADR-0001'), 'see [id] and [id]');
    assert.strictEqual(
      manifest.sanitizeMessage('\n\u001B[31mError: expected 3 for ACME-I-0001\u001B[0m\n  at cart.test.ts:9'),
      'Error: expected 3 for [id]'
    );
    const longEmoji = '\uD83D\uDE00'.repeat(2010);
    assert.strictEqual(Array.from(manifest.sanitizeMessage(longEmoji)).length, 2000);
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
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'COM1.ndjson')));

    const realDir = path.join(tmpRoot, 'real-dir');
    fs.mkdirSync(realDir, { recursive: true });
    const linkDir = path.join(tmpRoot, 'junction-dir');
    try {
      fs.symlinkSync(realDir, linkDir, 'dir');
    } catch (err) {
      if (!err || (err.code !== 'EPERM' && err.code !== 'EACCES' && err.code !== 'ENOTSUP')) {
        throw err;
      }
      fs.symlinkSync(realDir, linkDir, 'junction');
    }
    assert.throws(() => {
      manifest.writeNdjsonAtomically(path.join(linkDir, 'escape.ndjson'), [
        manifest.formatHeaderLine('test', '16.0.0')
      ]);
    });
    assert.strictEqual(fs.existsSync(path.join(realDir, 'escape.ndjson')), false);
  });

  test('safe atomic writer preserves primary error when cleanup unlinkSync fails in finally', () => {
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
        (thrown) => thrown === primaryErr
      );
      assert.strictEqual(leftoverTemps.length, 1);
    } finally {
      fs.renameSync = origRename;
      fs.unlinkSync = origUnlink;
      for (const tempFile of leftoverTemps) {
        try {
          fs.unlinkSync(tempFile);
        } catch (_ignored) {
          // temp file already absent
        }
      }
    }
  });

  test('Jest reporter writes manifest and results with flaky retries, disabled tests, and masked ledger IDs', () => {
    const projectRoot = path.join(tmpRoot, 'jest-proj');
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
    assert.strictEqual(rawManifest.includes('ACME-'), false);
    assert.strictEqual(rawResults.includes('ACME-'), false);
    assert.strictEqual(rawManifest.includes('project_id'), false);
    assert.strictEqual(rawResults.includes('project_id'), false);

    const mLines = readNdjson(manifestOut);
    assert.strictEqual(mLines[0].format_version, 1);
    assert.strictEqual(mLines[0].kind, 'header');
    assert.strictEqual(mLines[0].tool, 'veridger-jest-reporter');
    assert.strictEqual(mLines[0].tool_version, manifest.DEFAULT_TOOL_VERSION);
    const mByKey = new Map(mLines.slice(1).map((r) => [r.key, r]));
    assert.strictEqual(mByKey.get('Cart adds item').name, 'adds item ([id])');
    assert.strictEqual(mByKey.get('Cart adds item').path, 'src/cart.test.ts');
    assert.deepStrictEqual(mByKey.get('Cart adds item').tags, ['fast', 'unit']);
    assert.strictEqual(mByKey.get('Cart adds item').disabled, undefined);
    assert.strictEqual(mByKey.get('Cart disabled case').disabled, true);
    assert.strictEqual(mByKey.get('Cart todo case').disabled, true);

    const rLines = readNdjson(resultsOut);
    const rByKey = new Map(rLines.slice(1).map((r) => [r.key, r]));
    assert.deepStrictEqual(rByKey.get('Cart adds item'), {
      format_version: 1,
      kind: 'result',
      key: 'Cart adds item',
      outcome: 'PASS',
      duration_ms: 12
    });
    assert.deepStrictEqual(rByKey.get('Cart retries network mock'), {
      format_version: 1,
      kind: 'result',
      key: 'Cart retries network mock',
      outcome: 'PASS',
      flaky: true,
      attempts: 3,
      duration_ms: 34,
      message: 'Error: timed out [id]'
    });
    assert.strictEqual(rByKey.get('Cart disabled case').outcome, 'SKIP');
    assert.strictEqual(rByKey.get('Cart fails assertion').outcome, 'FAIL');
    assert.strictEqual(rByKey.get('Cart fails assertion').attempts, 2);
    assert.strictEqual(rByKey.get('Cart fails assertion').message, 'Error: expect(received).toBe(expected) [id]');
    assert.strictEqual(rByKey.get('Cart crashes with type error').outcome, 'ERROR');
    assert.strictEqual(rByKey.get('src/broken.test.ts').outcome, 'ERROR');
  });

  test('Vitest reporter handles both v1/v2 onFinished and v3/v4 onTestRunEnd APIs', () => {
    const projectRoot = path.join(tmpRoot, 'vitest-proj');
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
                meta: { tags: ['checkout'] },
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

    const m1ByKey = new Map(readNdjson(m1).slice(1).map((r) => [r.key, r]));
    const r1ByKey = new Map(readNdjson(r1).slice(1).map((r) => [r.key, r]));
    assert.strictEqual(m1ByKey.get('Order creates order').framework, 'vitest');
    assert.deepStrictEqual(m1ByKey.get('Order creates order').tags, ['checkout']);
    assert.strictEqual(m1ByKey.get('Order skipped in source').disabled, true);
    assert.strictEqual(m1ByKey.get('Order skipped at runtime').disabled, undefined);
    assert.strictEqual(r1ByKey.get('Order retries payment').outcome, 'PASS');
    assert.strictEqual(r1ByKey.get('Order retries payment').flaky, true);
    assert.strictEqual(r1ByKey.get('Order retries payment').attempts, 2);
    assert.strictEqual(r1ByKey.get('Order retries payment').message, 'gateway busy [id]');
    assert.strictEqual(r1ByKey.get('Order skipped in source').outcome, 'SKIP');
    assert.strictEqual(r1ByKey.get('Order skipped at runtime').outcome, 'SKIP');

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
              fullName: 'Cart v3 flaky',
              name: 'v3 flaky',
              options: { mode: 'run' },
              meta: () => ({ tags: ['e2e'] }),
              result: () => ({ state: 'passed', errors: [{ message: 'retry once' }] }),
              diagnostic: () => ({ duration: 22, retryCount: 1, flaky: true })
            },
            {
              fullName: 'Cart v3 todo',
              name: 'v3 todo',
              options: { mode: 'todo' },
              meta: () => ({}),
              result: () => ({ state: 'skipped' }),
              diagnostic: () => ({})
            }
          ]
        }
      }
    ]);

    const m2ByKey = new Map(readNdjson(m2).slice(1).map((r) => [r.key, r]));
    const r2ByKey = new Map(readNdjson(r2).slice(1).map((r) => [r.key, r]));
    assert.strictEqual(m2ByKey.get('Cart v3 todo').disabled, true);
    assert.strictEqual(r2ByKey.get('Cart v3 flaky').flaky, true);
    assert.strictEqual(r2ByKey.get('Cart v3 flaky').attempts, 2);
  });

  test('Static JS/TS test discovery collects nested suites, skip/xit/todo, and never executes user code', () => {
    const projectRoot = path.join(tmpRoot, 'discover-proj');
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
        "  it('adds an item', () => { const re = /foo\\/bar/; });",
        "  test.skip('skips directly', () => {});",
        "  xit('legacy xit', () => {});",
        "  test.todo('planned todo');",
        "  describe.skip('Disabled group', () => {",
        "    it('inherits disabled', () => {});",
        "  });",
        "  xdescribe('Legacy disabled group', () => {",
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
    assert.strictEqual(lines[0].tool, 'veridger-jest-discover');
    const byKey = new Map(lines.slice(1).map((r) => [r.key, r]));
    assert.strictEqual(byKey.get('Cart adds an item').disabled, undefined);
    assert.strictEqual(byKey.get('Cart adds an item').path, 'src/cart.test.ts');
    assert.strictEqual(byKey.get('Cart skips directly').disabled, true);
    assert.strictEqual(byKey.get('Cart legacy xit').disabled, true);
    assert.strictEqual(byKey.get('Cart planned todo').disabled, true);
    assert.strictEqual(byKey.get('Cart Disabled group inherits disabled').disabled, true);
    assert.strictEqual(byKey.get('Cart Legacy disabled group also disabled').disabled, true);
    assert.strictEqual(byKey.get('Cart handles %i').disabled, undefined);
  });

  test('veridgerCase SDK attaches normalized metadata, wraps frozen functions, and rejects ledger IDs', () => {
    const fn = sdk.veridgerCase(
      { key: 'auth.login.stable', name: 'Login check', tags: ['security', 'auth', 'security'] },
      (x) => x * 2
    );
    assert.strictEqual(fn(21), 42);
    const meta = sdk.getVeridgerCaseMeta(fn);
    assert.deepStrictEqual(meta, { key: 'auth.login.stable', name: 'Login check', tags: ['auth', 'security'] });
    assert.strictEqual(sdk.getVeridgerCaseMeta(() => {}), null);

    const frozen = Object.freeze(() => 'ok');
    const wrapped = sdk.veridgerCase({ key: 'frozen.case' }, frozen);
    assert.strictEqual(wrapped(), 'ok');
    assert.strictEqual(sdk.getVeridgerCaseMeta(wrapped).key, 'frozen.case');

    assert.throws(() => sdk.veridgerCase({ key: 'PRJ-I-0001' }, () => {}), /ledger ID/i);
    assert.throws(() => sdk.veridgerCase({ key: 'valid' }, 'not-a-fn'), TypeError);
  });

  test('discoverInSource extracts veridgerCase metadata and node:test { skip: true } / { todo: true } options', () => {
    const projectRoot = path.join(tmpRoot, 'sdk-discover');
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
        "  it('rejects expired', veridgerCase({ key: 'auth.expired', name: 'Expired token rejected', tags: ['sec', 'fast'] }, () => {}));",
        "  test('skipped node test', { skip: true }, () => {});",
        "  test('todo node test', { todo: 'later' }, () => {});",
        "});"
      ].join('\n'),
      'utf8'
    );
    const discovered = discover.discoverFiles([srcDir], { projectRoot, framework: 'node-test' });
    const byKey = new Map(discovered.map((c) => [c.key, c]));
    assert.strictEqual(discovered.length, 3);
    assert.strictEqual(byKey.get('auth.expired').name, 'Expired token rejected');
    assert.deepStrictEqual(byKey.get('auth.expired').tags, ['fast', 'sec']);
    assert.strictEqual(byKey.get('auth.expired').disabled, false);
    assert.strictEqual(byKey.get('Auth skipped node test').disabled, true);
    assert.strictEqual(byKey.get('Auth todo node test').disabled, true);
  });

  test('node:test custom reporter collects leaf events and skips parent suite wrappers', () => {
    const projectRoot = path.join(tmpRoot, 'node-rep');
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
    const byKey = new Map(out.results.map((r) => [r.key, r]));
    assert.strictEqual(byKey.get('Math adds').outcome, 'PASS');
    assert.strictEqual(byKey.get('Math fails assertion').outcome, 'FAIL');
    assert.strictEqual(byKey.get('Math skipped case').outcome, 'SKIP');
    const caseByKey = new Map(out.cases.map((c) => [c.key, c]));
    assert.strictEqual(caseByKey.get('Math skipped case').disabled, true);
    assert.strictEqual(caseByKey.get('Math adds').path, 'test/math.test.js');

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
    assert.deepStrictEqual(parallelOut.cases.map((c) => c.key).sort(), ['Alpha case A', 'Beta case B']);
  });

  process.stdout.write(`ALL ${passed} JS ADAPTER TESTS PASSED\n`);
} finally {
  fs.rmSync(tmpRoot, { recursive: true, force: true });
}
