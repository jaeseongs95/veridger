// SPDX-License-Identifier: AGPL-3.0-or-later
//
// Runs the reporters of adapters/js in real Jest and Vitest runs, one of every version that docs/test-adapters.md names. Each folder
// here holds the lock file of one version. The run installs it below build/, with the registry that npm is configured for.
'use strict';

const assert = require('node:assert');
const { spawnSync } = require('node:child_process');
const { createHash } = require('node:crypto');
const fs = require('node:fs');
const path = require('node:path');
const { test } = require('node:test');
const { veridgerCase, veridgerKind } = require('../js/veridger-sdk.js');

veridgerKind('INT');

// The settings of the run that this file belongs to are not those of the runs that its tests start.
for (const name of Object.keys(process.env)) {
  if (name.startsWith('VERIDGER_')) {
    delete process.env[name];
  }
}

const REPOSITORY = path.resolve(__dirname, '../..');
const BUILD = path.join(REPOSITORY, 'build', 'frameworks');
const ADAPTER_FILES = ['package.json', 'veridger-sdk.js', 'veridger-manifest.js', 'veridger-js-discover.js', 'veridger-run-recorder.js',
  'veridger-jest-reporter.js', 'veridger-vitest-reporter.js'];
// npm is run by the node that runs this file, without a shell: npm-cli.js lies beside node on Windows and in lib/ elsewhere
const NPM_CLI = [path.join(path.dirname(process.execPath), 'node_modules', 'npm', 'bin', 'npm-cli.js'),
  path.join(path.dirname(process.execPath), '..', 'lib', 'node_modules', 'npm', 'bin', 'npm-cli.js')].find((file) => fs.existsSync(file));
assert.ok(NPM_CLI, `no npm beside ${process.execPath}`);
// the project has the adapter as npm installs it, so the names that docs/test-adapters.md gives are the ones that run
const PACKAGE = JSON.parse(fs.readFileSync(path.join(REPOSITORY, 'adapters', 'js', 'package.json'), 'utf8')).name;

const CART = `
veridgerKind('UNIT');
describe('Cart', () => {
  test('adds an item', veridgerCase('SHOP-TC-UNIT-0001', () => {}));
  test('loses an item', veridgerCase('SHOP-TC-UNIT-0002', () => { throw new Error('the item is gone'); }));
  test.skip('waits for stock', veridgerCase('SHOP-TC-UNIT-0003', () => {}));
  test.each([1, 2])('adds %d items', veridgerCase('SHOP-TC-UNIT-0004', (count) => { if (count === 2) { throw new Error('one too many'); } }));
  test('names no test case', () => {});
});
`;
const BROKEN = `
veridgerKind('UNIT');
beforeAll(() => { throw new Error('no database'); });
test('reads the stock', veridgerCase('SHOP-TC-UNIT-0005', () => {}));
`;
const UNLOADED = `
veridgerKind('UNIT');
test('reads the prices', veridgerCase('SHOP-TC-UNIT-0006', () => {}));
throw new Error('no price list');
`;
const LOCKED = `
veridgerKind('UNIT');
beforeEach(() => { throw new Error('the door is locked'); });
test('opens the shop', veridgerCase('SHOP-TC-UNIT-0007', () => {}));
`;
// What the source switches off (SHOP-TC-UNIT-0003) has no result, and SHOP-TC-UNIT-0005 differs: see "beforeAll" below.
const OUTCOMES = {
  'SHOP-TC-UNIT-0001': 'PASS', 'SHOP-TC-UNIT-0002': 'FAIL', 'SHOP-TC-UNIT-0004': 'FAIL', 'SHOP-TC-UNIT-0006': 'ERROR',
  'SHOP-TC-UNIT-0007': 'FAIL'
};

const CLOSED = `
veridgerKind('UNIT');
test('closes the shop', veridgerCase('SHOP-TC-UNIT-0008', () => {}));
`;

// The run of these two ends at the first failure. The frameworks run the longer file first when they know no times of the files.
// Jest starts the second one while its output drains, so that test must not end by itself.
const FIRST = `
veridgerKind('UNIT');
test('passes before', veridgerCase('SHOP-TC-UNIT-0009', () => {}));
test('fails', veridgerCase('SHOP-TC-UNIT-0001', () => { throw new Error('stop'); }));
${'// a longer file\n'.repeat(200)}`;
const SECOND = `
veridgerKind('UNIT');
test('never ends', veridgerCase('SHOP-TC-UNIT-0002', () => new Promise(() => {})));
`;

// One title of every way that jest-each fills a name, each on a test case of its own; the last one fails.
const EACH = [
  "veridgerKind('UNIT');",
  "test.each([['bob']])('greets %s once', veridgerCase('SHOP-TC-UNIT-0101', () => {}));",
  "test.each`\n  name\n  ${'bob'}\n`('hello $name. bye', veridgerCase('SHOP-TC-UNIT-0102', () => {}));",
  "test.each`\n  n\n  ${1}\n`('100%% of %s is $n', veridgerCase('SHOP-TC-UNIT-0103', () => {}));",
  "test.each([{ user: { name: 'bob' }, 이름: 'kim' }])('user $user.name. and $이름. done', veridgerCase('SHOP-TC-UNIT-0104', () => {}));",
  "test.each([['a'], ['b']])('row %# here', veridgerCase('SHOP-TC-UNIT-0105', () => {}));",
  "test.each([['a']])('case %$ closed', veridgerCase('SHOP-TC-UNIT-0106', () => {}));",
  "test.each([[50]])('%d%% full of $cup', veridgerCase('SHOP-TC-UNIT-0107', () => {}));",
  "test.each([[{ a: 1 }, { b: 2 }]])('%o and %j end', veridgerCase('SHOP-TC-UNIT-0108', () => {}));",
  "test.each([[1.5, 2.5, 3]])('numbers %i, %f, %p end', veridgerCase('SHOP-TC-UNIT-0109', () => { throw new Error('off by one'); }));"
].join('\n');

// The positions of an array row and the number of a row, which only Vitest fills into a name; the last one fails.
const POSITIONS = [
  "veridgerKind('UNIT');",
  "test.each([[1, 2]])('adds $0 and $1', veridgerCase('SHOP-TC-UNIT-0201', () => {}));",
  "test.for([['a', { name: 'n' }]])('row $# is $1.name', veridgerCase('SHOP-TC-UNIT-0202', () => { throw new Error('off by one'); }));"
].join('\n');

const FRAMEWORKS = {
  jest: {
    header: `const { veridgerCase, veridgerKind } = require('${PACKAGE}/veridger-sdk.js');\n`,
    config: (reporter) => `module.exports = { testEnvironment: 'node', cache: false, reporters: ['default', ${reporter}] };\n`,
    configFile: 'jest.config.js',
    command: ['../node_modules/jest/bin/jest.js', '--ci', '--runInBand'],
    // Jest hands the failure of the hook to each test, and nothing in it tells the two apart
    beforeAll: 'FAIL',
    // Jest reads --bail=1 as no limit at all
    bail: '--bail',
    // Jest names no test of a file that it never started
    unstarted: {}
  },
  vitest: {
    header: `import { beforeAll, beforeEach, describe, test } from 'vitest';\nimport { veridgerCase, veridgerKind } from '${PACKAGE}/veridger-sdk.js';\n`,
    config: (reporter) => `export default { test: { fileParallelism: false, reporters: ['default', ${reporter}] } };\n`,
    configFile: 'vitest.config.mjs',
    command: ['../node_modules/vitest/vitest.mjs', 'run'],
    beforeAll: 'ERROR',
    bail: '--bail=1',
    unstarted: { 'SHOP-TC-UNIT-0002': 'ERROR' }
  }
};

function versionsOf(framework) {
  return fs.readdirSync(__dirname).filter((name) => name.startsWith(`${framework}-`)).sort((a, b) => a.localeCompare(b));
}

/**
 * The folder with the packages of a version, which every run shares and none changes: a lock file has one of its own, and it takes its
 * name only when it is whole. Of two runs that install at the same time one gives the folder its name, and the other takes that one.
 */
function packagesOf(version) {
  const locked = fs.readFileSync(path.join(__dirname, version, 'package-lock.json'));
  const packages = path.join(BUILD, `${version}-${createHash('sha256').update(locked).digest('hex').slice(0, 16)}`);
  if (fs.existsSync(packages)) {
    return packages;
  }
  fs.mkdirSync(BUILD, { recursive: true });
  const installing = fs.mkdtempSync(path.join(BUILD, `${version}-installing-`));
  try {
    for (const name of ['package.json', 'package-lock.json']) {
      fs.copyFileSync(path.join(__dirname, version, name), path.join(installing, name));
    }
    const npm = spawnSync(process.execPath, [NPM_CLI, 'ci', '--ignore-scripts', '--no-audit', '--no-fund'],
      { cwd: installing, stdio: ['ignore', 'pipe', 'pipe'], encoding: 'utf8', shell: false });
    assert.strictEqual(npm.status, 0, `npm ci of ${version} failed: ${npm.error || npm.stderr}`);
    try {
      fs.renameSync(installing, packages);
    } catch (error) {
      if (!fs.existsSync(packages)) {
        throw error;
      }
    }
  } finally {
    fs.rmSync(installing, { recursive: true, force: true });
  }
  return packages;
}

/** A project that only this test has, inside the folder of the packages, so that node finds them; it goes away with the test. */
function install(t, version) {
  const packages = packagesOf(version);
  const project = fs.mkdtempSync(path.join(packages, 'project-'));
  t.after(() => fs.rmSync(project, { recursive: true, force: true }));
  fs.copyFileSync(path.join(packages, 'package.json'), path.join(project, 'package.json'));
  const adapter = path.join(project, 'node_modules', PACKAGE);
  fs.mkdirSync(adapter, { recursive: true });
  for (const name of ADAPTER_FILES) {
    fs.copyFileSync(path.join(REPOSITORY, 'adapters', 'js', name), path.join(adapter, name));
  }
  return project;
}

function linesOf(file) {
  return fs.readFileSync(file, 'utf8').trim().split('\n').map((line) => JSON.parse(line));
}

/** The test cases and their outcomes that the reporter leaves of a run of the files, and what the manifest names. */
function run(name, project, files, ...options) {
  const framework = FRAMEWORKS[name];
  for (const file of fs.readdirSync(project).filter((entry) => entry.endsWith('.test.js') || entry.endsWith('.ndjson'))) {
    fs.unlinkSync(path.join(project, file));
  }
  for (const [file, source] of Object.entries(files)) {
    fs.writeFileSync(path.join(project, file), framework.header + source);
  }
  fs.writeFileSync(path.join(project, framework.configFile), framework.config(JSON.stringify([
    `${PACKAGE}/veridger-${name}-reporter.js`, { manifestOut: 'manifest.ndjson', resultsOut: 'results.ndjson', suite: 'shop', projectRoot: '.' }])));
  const ran = spawnSync(process.execPath, [...framework.command, ...options], { cwd: project, encoding: 'utf8' });
  const output = `${ran.stdout}\n${ran.stderr}`;
  assert.strictEqual(ran.status, 1, output);
  assert.ok(fs.existsSync(path.join(project, 'results.ndjson')), output);
  const results = linesOf(path.join(project, 'results.ndjson')).filter((line) => line.kind === 'result');
  const tests = linesOf(path.join(project, 'manifest.ndjson')).filter((line) => line.kind === 'test');
  assert.ok(tests.every((entry) => entry.framework === name && entry.case_kind === 'UNIT'));
  return { output, results, tests, outcomes: Object.fromEntries(results.map((line) => [line.case_id, line.outcome])) };
}

function checkVersion(t, name, version) {
  const project = install(t, version);
  /** @type {{ devDependencies: Record<string, string> }} */
  const fixture = JSON.parse(fs.readFileSync(path.join(__dirname, version, 'package.json'), 'utf8'));
  const wanted = fixture.devDependencies[name];
  const real = JSON.parse(fs.readFileSync(path.join(project, '..', 'node_modules', name, 'package.json'), 'utf8')).version;
  assert.strictEqual(real, wanted);

  const whole = run(name, project, { 'cart.test.js': CART, 'stock.test.js': BROKEN, 'prices.test.js': UNLOADED,
    'door.test.js': LOCKED });
  assert.deepStrictEqual(whole.outcomes, { ...OUTCOMES, 'SHOP-TC-UNIT-0005': FRAMEWORKS[name].beforeAll }, whole.output);
  const each = whole.results.find((line) => line.case_id === 'SHOP-TC-UNIT-0004');
  assert.deepStrictEqual(each.parts.map((part) => part.outcome).sort((a, b) => a.localeCompare(b)), ['FAIL', 'PASS']);
  assert.match(whole.results.find((line) => line.case_id === 'SHOP-TC-UNIT-0002').message, /the item is gone/);
  assert.ok(whole.tests.some((entry) => entry.name === 'cart.test.js > Cart > adds an item' && entry.path === 'cart.test.js'));

  assert.strictEqual(whole.tests.find((entry) => entry.case_ids.includes('SHOP-TC-UNIT-0003')).disabled, true);

  const chosen = run(name, project, { 'cart.test.js': CART, 'door.test.js': CLOSED }, '-t', 'Cart');
  assert.deepStrictEqual(chosen.outcomes, { 'SHOP-TC-UNIT-0001': 'PASS', 'SHOP-TC-UNIT-0002': 'FAIL', 'SHOP-TC-UNIT-0004': 'FAIL',
    'SHOP-TC-UNIT-0008': 'SKIP' }, chosen.output);

  const stopped = run(name, project, { 'first.test.js': FIRST, 'second.test.js': SECOND }, FRAMEWORKS[name].bail);
  assert.deepStrictEqual(stopped.outcomes, { 'SHOP-TC-UNIT-0001': 'FAIL', 'SHOP-TC-UNIT-0009': 'ERROR',
    ...FRAMEWORKS[name].unstarted }, stopped.output);
}

test('the Jest reporter keeps the result of every test case whose name jest-each filled in', veridgerCase('PG_LEDGER_MCP-TC-INT-10662',
  async (t) => {
    for (const version of versionsOf('jest')) {
      await t.test(version, (each) => {
        const ran = run('jest', install(each, version), { 'each.test.js': EACH });
        const expected = Object.fromEntries(Array.from({ length: 9 }, (_, k) => [`SHOP-TC-UNIT-010${k + 1}`, k === 8 ? 'FAIL' : 'PASS']));
        assert.deepStrictEqual(ran.outcomes, expected, ran.output);
      });
    }
  }));

async function checkVersions(t, name) {
  const versions = versionsOf(name);
  // the document names the versions that run here, and no other
  const documented = fs.readFileSync(path.join(REPOSITORY, 'docs', 'test-adapters.md'), 'utf8')
    .match(new RegExp(`real runs of .*?\\b${name} (\\d+(?:(?:, | and )\\d+)*)`, 'i'));
  assert.deepStrictEqual(versions, documented[1].match(/\d+/g).map((major) => `${name}-${major}`));
  for (const version of versions) {
    await t.test(version, (each) => checkVersion(each, name, version));
  }
}

test('the Jest reporter records what a real run of every supported version did', veridgerCase('PG_LEDGER_MCP-TC-INT-10347',
  (t) => checkVersions(t, 'jest')));

test('the Vitest reporter records what a real run of every supported version did', veridgerCase('PG_LEDGER_MCP-TC-INT-10348',
  (t) => checkVersions(t, 'vitest')));

test('the Vitest reporter keeps the result of every test case whose name a position or a row number filled in',
  veridgerCase('PG_LEDGER_MCP-TC-INT-10761', async (t) => {
    for (const version of versionsOf('vitest')) {
      await t.test(version, (each) => {
        const ran = run('vitest', install(each, version), { 'each.test.js': POSITIONS });
        assert.deepStrictEqual(ran.outcomes, { 'SHOP-TC-UNIT-0201': 'PASS', 'SHOP-TC-UNIT-0202': 'FAIL' }, ran.output);
      });
    }
  }));
