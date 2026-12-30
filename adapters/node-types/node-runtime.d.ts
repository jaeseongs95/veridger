// SPDX-License-Identifier: AGPL-3.0-or-later

// What the scripts of adapters/js and adapters/frameworks use of Node.js, and nothing else, so that an editor checks each use
// without a package to install: the adapters have no package dependency, also not for their development. A script that begins to
// use another part of Node.js adds it here. Nothing loads this file at run time, and a project that takes the adapters does not
// need it: it stays out of adapters/js, for its global names would collide there with the types of Node.js (@types/node) of that
// project.

interface NodeBytes extends Uint8Array {
  subarray(start?: number, end?: number): NodeBytes;
  toString(encoding?: string): string;
}

interface NodeOutput {
  write(text: string): boolean;
}

interface NodeCpuUsage {
  user: number;
  system: number;
}

interface NodeLoadedModule {
  exports: any;
}

interface NodeRequire {
  (id: string): any;
  main: NodeLoadedModule | undefined;
}

declare var require: NodeRequire;
declare var module: NodeLoadedModule;
declare var __dirname: string;

declare var Buffer: {
  alloc(size: number): NodeBytes;
  byteLength(text: string, encoding?: string): number;
  from(bytes: number[]): NodeBytes;
};

declare var process: {
  argv: string[];
  env: Record<string, string | undefined>;
  execPath: string;
  exitCode: number | string | null | undefined;
  pid: number;
  stderr: NodeOutput;
  stdout: NodeOutput;
  cpuUsage(previous?: NodeCpuUsage): NodeCpuUsage;
  cwd(): string;
  exit(code: number): never;
};

declare module 'node:assert' {
  type Expected = RegExp | Function | object;

  function deepStrictEqual(actual: unknown, expected: unknown, message?: string): void;
  function doesNotThrow(action: () => unknown, message?: string): void;
  function match(text: string, pattern: RegExp, message?: string): void;
  function notStrictEqual(actual: unknown, expected: unknown, message?: string): void;
  function ok(value: unknown, message?: string): void;
  function strictEqual(actual: unknown, expected: unknown, message?: string): void;
  function throws(action: () => unknown, expected?: Expected, message?: string): void;
}

declare module 'node:child_process' {
  interface SpawnSyncOptionsWithStringEncoding {
    cwd?: string;
    encoding: 'utf8';
    env?: Record<string, string | undefined>;
    shell?: boolean;
    stdio?: ('ignore' | 'inherit' | 'pipe')[];
  }

  interface SpawnSyncReturns {
    /** Set when the program could not be started or was stopped. */
    error?: Error;
    status: number | null;
    stderr: string;
    stdout: string;
  }

  function spawnSync(command: string, args: string[], options: SpawnSyncOptionsWithStringEncoding): SpawnSyncReturns;
}

declare module 'node:crypto' {
  interface Hash {
    digest(encoding: 'hex'): string;
    update(text: string, encoding: 'utf8'): Hash;
  }

  function createHash(algorithm: string): Hash;
  function randomUUID(): string;
}

declare module 'node:fs' {
  interface BigIntStats {
    dev: bigint;
    ino: bigint;
    size: bigint;
    isDirectory(): boolean;
    isFile(): boolean;
    isSymbolicLink(): boolean;
  }

  interface Stats {
    isDirectory(): boolean;
    isFile(): boolean;
    isSymbolicLink(): boolean;
  }

  interface Dirent {
    name: string;
    isSymbolicLink(): boolean;
  }

  /** O_NOFOLLOW is missing where the system has no such flag. */
  const constants: { O_NOFOLLOW?: number; O_RDONLY: number };

  function closeSync(fd: number): void;
  function copyFileSync(from: string, to: string): void;
  function cpSync(from: string, to: string, options?: { recursive?: boolean }): void;
  function existsSync(path: string): boolean;
  function fstatSync(fd: number, options: { bigint: true }): BigIntStats;
  function lstatSync(path: string, options: { bigint: true }): BigIntStats;
  function lstatSync(path: string): Stats;
  function mkdirSync(path: string, options?: { recursive?: boolean }): string | undefined;
  function mkdtempSync(prefix: string): string;
  function openSync(path: string, flags: string | number, mode?: number): number;
  function readFileSync(path: string, encoding: 'utf8'): string;
  function readSync(fd: number, buffer: Uint8Array, offset: number, length: number, position: number): number;
  function readdirSync(path: string, options: { withFileTypes: true }): Dirent[];
  function readdirSync(path: string): string[];
  function renameSync(from: string, to: string): void;
  function rmSync(path: string, options?: { force?: boolean; recursive?: boolean }): void;
  function symlinkSync(target: string, path: string, type?: 'dir' | 'file' | 'junction'): void;
  function unlinkSync(path: string): void;
  function writeFileSync(file: string | number, data: string | Uint8Array, encoding?: 'utf8'): void;
}

declare module 'node:os' {
  function tmpdir(): string;
}

declare module 'node:path' {
  interface ParsedPath {
    root: string;
  }

  const sep: string;

  function basename(path: string, suffix?: string): string;
  function dirname(path: string): string;
  function isAbsolute(path: string): boolean;
  function join(...parts: string[]): string;
  function parse(path: string): ParsedPath;
  function relative(from: string, to: string): string;
  function resolve(...parts: string[]): string;
}

declare module 'node:url' {
  function pathToFileURL(path: string): URL;
}

declare module 'node:util' {
  function format(format: unknown, ...values: unknown[]): string;
}
