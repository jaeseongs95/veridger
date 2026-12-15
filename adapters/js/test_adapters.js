// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const assert = require('assert');
const childProcess = require('child_process');
const fs = require('fs');
const os = require('os');
const path = require('path');
const url = require('url');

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
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'NUL .ndjson')));
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'CON .txt')));
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'LPT1.')));
    assert.throws(() => manifest.validateOutputPath(path.join(tmpRoot, 'COM1.ndjson')));

    const realDir = path.join(tmpRoot, 'real-dir');
    const nestedReal = path.join(realDir, 'sub');
    fs.mkdirSync(nestedReal, { recursive: true });
    fs.writeFileSync(path.join(nestedReal, 'secret.test.js'), "test('leaked', () => {});\n", 'utf8');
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
    assert.throws(() => {
      manifest.writeNdjsonAtomically(path.join(linkDir, 'sub', 'escape.ndjson'), [
        manifest.formatHeaderLine('test', '16.0.0')
      ]);
    });
    assert.strictEqual(fs.existsSync(path.join(realDir, 'escape.ndjson')), false);
    assert.strictEqual(fs.existsSync(path.join(nestedReal, 'escape.ndjson')), false);

    // Discovery refuses direct and ancestor junctions/symlinks, drive-relative paths, and reserved names
    assert.throws(() => discover.discoverFiles([linkDir]));
    assert.throws(() => discover.discoverFiles([path.join(linkDir, 'sub')]));
    assert.throws(() => discover.discoverFiles([path.join(linkDir, 'sub', 'secret.test.js')]));
    assert.throws(() => discover.discoverFiles(['C:rel.test.js']));
    assert.throws(() => discover.discoverFiles([path.join(tmpRoot, 'NUL .test.js')]));
    assert.throws(() => discover.runCli([
      `--out=${path.join(tmpRoot, 'ok-out.ndjson')}`,
      `--root=${path.join(linkDir, 'sub')}`,
      realDir
    ]));
    const listFile = path.join(nestedReal, 'files.txt');
    fs.writeFileSync(listFile, `${path.join(nestedReal, 'secret.test.js')}\n`, 'utf8');
    assert.throws(() => discover.runCli([
      `--out=${path.join(tmpRoot, 'ok-out2.ndjson')}`,
      `--files-from=${path.join(linkDir, 'sub', 'files.txt')}`
    ]));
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

    const sealed = () => 'sealed-ok';
    sealed.tag = 7;
    Object.seal(sealed);
    const registeredSealed = sdk.veridgerCase({ key: 'sealed.case', tags: ['safe'] }, sealed);
    assert.strictEqual(registeredSealed(), 'sealed-ok');
    assert.strictEqual(registeredSealed.tag, 7);
    assert.deepStrictEqual(sdk.getVeridgerCaseMeta(registeredSealed), {
      key: 'sealed.case',
      name: null,
      tags: ['safe']
    });

    const nonExt = Object.preventExtensions(() => 'nonext-ok');
    const registeredNonExt = sdk.veridgerCase({ key: 'nonext.case' }, nonExt);
    assert.strictEqual(registeredNonExt(), 'nonext-ok');
    assert.strictEqual(sdk.getVeridgerCaseMeta(registeredNonExt).key, 'nonext.case');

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

  test('JS static parser handles options, arrow bodies, nested objects, templates, subtests, and tag merges accurately', () => {
    const projectRoot = path.join(tmpRoot, 'lexer-edge-proj');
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
        'it(\'nested object meta\', veridgerCase({ key: \'real.key\', nested: { key: \'hijacked.key\' }, tags: [\'one\'] }, () => {}));',
        'test(\'outer parent\', async (t) => {',
        '  await t.test(\'inner child\', () => {});',
        '  await t.test(\'inner custom\', veridgerCase({ key: \'sub.custom\', name: \'Custom Sub\', tags: [\'sub\'] }, () => {}));',
        '});'
      ].join('\n'),
      'utf8'
    );
    const f2 = path.join(srcDir, 'test_dup.js');
    fs.writeFileSync(
      f2,
      "it('dup meta', veridgerCase({ key: 'real.key', tags: ['two'] }, () => {}));\n",
      'utf8'
    );

    const discovered = discover.discoverFiles([srcDir], { projectRoot, framework: 'node-test' });
    const byKey = new Map(discovered.map((c) => [c.key, c]));
    assert.strictEqual(byKey.has('INJECTED_FAKE'), false);
    assert.strictEqual(byKey.has('hijacked.key'), false);
    assert.strictEqual(byKey.has('outer parent'), false);
    assert.strictEqual(byKey.get('active with skip in body').disabled, false);
    assert.strictEqual(byKey.get('empty skip string').disabled, false);
    assert.strictEqual(byKey.get('SuiteOpts child').disabled, false);
    assert.strictEqual(byKey.get('SkippedSuite disabled child').disabled, true);
    assert.deepStrictEqual(byKey.get('real.key').tags, ['one', 'two']);
    assert.strictEqual(byKey.get('outer parent inner child').disabled, false);
    assert.strictEqual(byKey.get('sub.custom').name, 'Custom Sub');
    assert.deepStrictEqual(byKey.get('sub.custom').tags, ['sub']);
  });

  test('Jest and Vitest reporters honor veridgerCase metadata from source files', () => {
    const projectRoot = path.join(tmpRoot, 'sdk-reporters');
    const srcFile = path.join(projectRoot, 'src', 'auth.test.js');
    fs.mkdirSync(path.dirname(srcFile), { recursive: true });
    fs.writeFileSync(
      srcFile,
      [
        "describe('Auth', () => {",
        "  it('rejects expired', veridgerCase({ key: 'auth.expired', name: 'Expired rejected', tags: ['sec'] }, () => {}));",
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
    assert.strictEqual(jCases[0].key, 'auth.expired');
    assert.strictEqual(jCases[0].name, 'Expired rejected');
    assert.deepStrictEqual(jCases[0].tags, ['sec']);
    assert.strictEqual(readNdjson(jRes)[1].key, 'auth.expired');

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
    assert.strictEqual(vCases[0].key, 'auth.expired');
    assert.strictEqual(vCases[0].name, 'Expired rejected');
    assert.deepStrictEqual(vCases[0].tags, ['sec']);
    assert.strictEqual(readNdjson(vRes)[1].key, 'auth.expired');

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
              options: { mode: 'run' },
              meta: () => ({}),
              result: () => ({ state: 'passed' }),
              diagnostic: () => ({ duration: 2 })
            }
          ]
        }
      }
    ]);
    assert.strictEqual(readNdjson(v3Man)[1].key, 'auth.expired');
    assert.strictEqual(readNdjson(v3Res)[1].key, 'auth.expired');
  });

  test('Real node --test with veridger-node-reporter matches veridgerCase, nested subtests, hook failures, and 2nd-file crashes', () => {
    const projectRoot = path.join(tmpRoot, 'real-node-test');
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
        "test('custom key test', veridgerCase({ key: 'auth.custom_key', name: 'Custom Auth', tags: ['sec'] }, () => {",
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

    const proc = childProcess.spawnSync(
      process.execPath,
      ['--test', `--test-reporter=${reporterUrl}`, okAndSubFile, hookFailFile, secondFileCrash],
      {
        cwd: projectRoot,
        env: Object.assign({}, process.env, {
          VERIDGER_MANIFEST_OUT: manifestOut,
          VERIDGER_RESULTS_OUT: resultsOut,
          VERIDGER_PROJECT_ROOT: projectRoot
        }),
        encoding: 'utf8'
      }
    );
    assert.notStrictEqual(proc.status, 0, 'node --test must exit non-zero on hook/file failures');
    assert.strictEqual(fs.existsSync(manifestOut), true, `manifest missing; stderr=${proc.stderr}`);
    assert.strictEqual(fs.existsSync(resultsOut), true, `results missing; stderr=${proc.stderr}`);

    const discovered = discover.discoverFiles([okAndSubFile], { projectRoot, framework: 'node-test' });
    const discoveredKeys = discovered.map((c) => c.key).sort();
    assert.deepStrictEqual(discoveredKeys, ['auth.custom_key', 'outer parent inner child']);

    const mByKey = new Map(readNdjson(manifestOut).slice(1).map((r) => [r.key, r]));
    const rByKey = new Map(readNdjson(resultsOut).slice(1).map((r) => [r.key, r]));

    assert.strictEqual(mByKey.get('auth.custom_key').name, 'Custom Auth');
    assert.deepStrictEqual(mByKey.get('auth.custom_key').tags, ['sec']);
    assert.strictEqual(rByKey.get('auth.custom_key').outcome, 'PASS');
    assert.strictEqual(rByKey.get('outer parent inner child').outcome, 'PASS');

    // Hook failure after passing leaf MUST be recorded as ERROR, never false 100% PASS
    assert.strictEqual(rByKey.get('HookSuite passes leaf').outcome, 'PASS');
    assert.strictEqual(rByKey.get('HookSuite').outcome, 'ERROR');
    assert.strictEqual(rByKey.get('HookSuite').message, 'teardown explosion');

    // 2nd/3rd file top-level load crash MUST be recorded as failure
    assert.ok(rByKey.has('test/03_crash.test.js'), 'crashed file must be present in results');
    assert.notStrictEqual(rByKey.get('test/03_crash.test.js').outcome, 'PASS');
  });

  process.stdout.write(`ALL ${passed} JS ADAPTER TESTS PASSED\n`);
} finally {
  fs.rmSync(tmpRoot, { recursive: true, force: true });
}
