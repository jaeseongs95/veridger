// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const fs = require('fs');
const path = require('path');
const manifest = require('./veridger-manifest.js');

const SUITE_NAMES = new Set(['describe', 'fdescribe', 'xdescribe', 'suite', 'context']);
const TEST_NAMES = new Set(['it', 'test', 'fit', 'xit', 'xtest']);
const DISABLED_CALLEES = new Set(['xdescribe', 'xit', 'xtest']);
const DISABLED_MODIFIERS = new Set(['skip', 'todo']);
const CHAIN_MODIFIERS = new Set([
  'skip', 'only', 'todo', 'each', 'for', 'concurrent', 'sequential',
  'shuffle', 'fails', 'skipIf', 'runIf', 'extend', 'scoped'
]);
const SKIPPED_DIRS = new Set(['.git', 'node_modules', 'dist', 'build', 'coverage', '.next', '.nuxt']);

function isIdentStart(ch) {
  return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || ch === '_' || ch === '$';
}

function isIdentPart(ch) {
  return isIdentStart(ch) || (ch >= '0' && ch <= '9');
}

function tokenize(source) {
  const tokens = [];
  const len = source.length;
  let i = 0;

  while (i < len) {
    const ch = source[i];
    if (ch === ' ' || ch === '\t' || ch === '\r' || ch === '\n') {
      i++;
      continue;
    }
    if (ch === '/' && i + 1 < len && source[i + 1] === '/') {
      i += 2;
      while (i < len && source[i] !== '\n') {
        i++;
      }
      continue;
    }
    if (ch === '/' && i + 1 < len && source[i + 1] === '*') {
      i += 2;
      while (i + 1 < len && !(source[i] === '*' && source[i + 1] === '/')) {
        i++;
      }
      i = Math.min(len, i + 2);
      continue;
    }
    if (ch === '\'' || ch === '"') {
      const parsed = readQuotedString(source, i, ch);
      tokens.push({ type: 'string', value: parsed.value });
      i = parsed.next;
      continue;
    }
    if (ch === '`') {
      const parsed = readTemplateLiteral(source, i);
      tokens.push({ type: parsed.dynamic ? 'template' : 'string', value: parsed.value });
      i = parsed.next;
      continue;
    }
    if (isIdentStart(ch)) {
      const start = i;
      i++;
      while (i < len && isIdentPart(source[i])) {
        i++;
      }
      tokens.push({ type: 'ident', value: source.slice(start, i) });
      continue;
    }
    if (ch >= '0' && ch <= '9') {
      const start = i;
      i++;
      while (i < len && (isIdentPart(source[i]) || source[i] === '.')) {
        i++;
      }
      tokens.push({ type: 'number', value: source.slice(start, i) });
      continue;
    }
    if (ch === '/' && mayStartRegex(tokens)) {
      i = skipRegexLiteral(source, i);
      tokens.push({ type: 'regex', value: '' });
      continue;
    }
    if ('{}().,;[]:=!&|^~+-*%<>?'.indexOf(ch) >= 0) {
      tokens.push({ type: 'punct', value: ch });
      i++;
      continue;
    }
    i++;
  }
  return tokens;
}

function mayStartRegex(tokens) {
  if (tokens.length === 0) {
    return true;
  }
  const prev = tokens[tokens.length - 1];
  if (prev.type === 'punct') {
    return prev.value !== '.' && prev.value !== ')' && prev.value !== ']' && prev.value !== '}';
  }
  if (prev.type === 'ident') {
    return prev.value === 'return' || prev.value === 'throw' || prev.value === 'case' || prev.value === 'in'
      || prev.value === 'of' || prev.value === 'typeof' || prev.value === 'void' || prev.value === 'delete'
      || prev.value === 'await' || prev.value === 'yield';
  }
  return false;
}

function skipRegexLiteral(source, start) {
  const len = source.length;
  let i = start + 1;
  let inClass = false;
  while (i < len) {
    const c = source[i];
    if (c === '\\') {
      i += 2;
      continue;
    }
    if (c === '\n' || c === '\r') {
      return i;
    }
    if (c === '[') {
      inClass = true;
    } else if (c === ']') {
      inClass = false;
    } else if (c === '/' && !inClass) {
      i++;
      while (i < len && isIdentPart(source[i])) {
        i++;
      }
      return i;
    }
    i++;
  }
  return i;
}

function readQuotedString(source, start, quote) {
  const len = source.length;
  let i = start + 1;
  let out = '';
  while (i < len) {
    const c = source[i++];
    if (c === quote) {
      return { value: out, next: i };
    }
    if (c === '\\' && i < len) {
      const esc = source[i++];
      if (esc === 'n') out += '\n';
      else if (esc === 'r') out += '\r';
      else if (esc === 't') out += '\t';
      else if (esc === '\\') out += '\\';
      else if (esc === '\'' || esc === '"') out += esc;
      else if (esc === 'u' && i + 4 <= len) {
        const hex = source.slice(i, i + 4);
        if (/^[0-9a-fA-F]{4}$/.test(hex)) {
          out += String.fromCharCode(parseInt(hex, 16));
          i += 4;
        } else {
          out += esc;
        }
      } else {
        out += esc;
      }
    } else {
      out += c;
    }
  }
  return { value: out, next: i };
}

function readTemplateLiteral(source, start) {
  const len = source.length;
  let i = start + 1;
  let out = '';
  let dynamic = false;
  while (i < len) {
    const c = source[i++];
    if (c === '`') {
      return { value: out, dynamic, next: i };
    }
    if (c === '\\' && i < len) {
      out += source[i++];
      continue;
    }
    if (c === '$' && i < len && source[i] === '{') {
      dynamic = true;
      i++;
      let depth = 1;
      while (i < len && depth > 0) {
        const inner = source[i++];
        if (inner === '{') depth++;
        else if (inner === '}') depth--;
      }
      continue;
    }
    out += c;
  }
  return { value: out, dynamic, next: i };
}

function skipBalanced(tokens, index, openChar, closeChar) {
  let depth = 0;
  let i = index;
  while (i < tokens.length) {
    const tok = tokens[i];
    if (tok.type === 'punct' && tok.value === openChar) {
      depth++;
    } else if (tok.type === 'punct' && tok.value === closeChar) {
      depth--;
      if (depth === 0) {
        return i + 1;
      }
    }
    i++;
  }
  return i;
}

function discoverInSource(source, filePath, options) {
  const framework = options.framework || 'jest';
  const projectRoot = options.projectRoot || process.cwd();
  const relPath = manifest.sanitizePath(filePath, projectRoot);
  const tokens = tokenize(source);
  const cases = [];
  const suiteStack = [];
  let braceDepth = 0;
  let i = 0;

  while (i < tokens.length) {
    const tok = tokens[i];
    if (tok.type === 'punct' && tok.value === '{') {
      braceDepth++;
      i++;
      continue;
    }
    if (tok.type === 'punct' && tok.value === '}') {
      braceDepth = Math.max(0, braceDepth - 1);
      while (suiteStack.length > 0 && braceDepth < suiteStack[suiteStack.length - 1].bodyDepth) {
        suiteStack.pop();
      }
      i++;
      continue;
    }

    const prev = i > 0 ? tokens[i - 1] : null;
    const isPropertyAccess = prev && prev.type === 'punct' && prev.value === '.';
    if (!isPropertyAccess && tok.type === 'ident' && (SUITE_NAMES.has(tok.value) || TEST_NAMES.has(tok.value))) {
      const isSuite = SUITE_NAMES.has(tok.value);
      let disabled = DISABLED_CALLEES.has(tok.value);
      let j = i + 1;

      while (j + 1 < tokens.length && tokens[j].type === 'punct' && tokens[j].value === '.'
             && tokens[j + 1].type === 'ident' && CHAIN_MODIFIERS.has(tokens[j + 1].value)) {
        const mod = tokens[j + 1].value;
        if (DISABLED_MODIFIERS.has(mod)) {
          disabled = true;
        }
        j += 2;
        if ((mod === 'each' || mod === 'for' || mod === 'skipIf' || mod === 'runIf')
            && j < tokens.length && tokens[j].type === 'punct' && tokens[j].value === '(') {
          j = skipBalanced(tokens, j, '(', ')');
        } else if (mod === 'each' && j < tokens.length && (tokens[j].type === 'string' || tokens[j].type === 'template')) {
          j++;
        }
      }

      if (j < tokens.length && tokens[j].type === 'punct' && tokens[j].value === '(') {
        const titleTok = tokens[j + 1];
        if (titleTok && titleTok.type === 'string' && titleTok.value.trim().length > 0) {
          const title = titleTok.value.trim();
          const inheritedDisabled = disabled || suiteStack.some((s) => s.disabled);
          if (isSuite) {
            const openBrace = findSuiteBodyOpenBrace(tokens, j);
            if (openBrace >= 0) {
              suiteStack.push({ title, disabled: inheritedDisabled, bodyDepth: braceDepth + 1 });
              i = openBrace;
              continue;
            }
          } else {
            const callEnd = skipBalanced(tokens, j, '(', ')');
            const extra = parseTestCallExtras(tokens, j, callEnd);
            const fullName = [...suiteStack.map((s) => s.title), title].join(' ');
            const finalKey = extra.key ? manifest.normalizeKey(extra.key) : manifest.normalizeKey(fullName);
            const finalName = extra.name || title;
            const finalTags = manifest.normalizeTags(extra.tags);
            cases.push({
              key: finalKey,
              framework,
              name: finalName,
              path: relPath,
              tags: finalTags,
              disabled: inheritedDisabled || extra.disabled
            });
            i = callEnd;
            continue;
          }
        }
      }
    }
    i++;
  }
  return cases;
}

function findSuiteBodyOpenBrace(tokens, openParenIndex) {
  let parenDepth = 0;
  for (let k = openParenIndex; k < tokens.length; k++) {
    const tok = tokens[k];
    if (tok.type === 'punct' && tok.value === '(') {
      parenDepth++;
    } else if (tok.type === 'punct' && tok.value === ')') {
      parenDepth--;
      if (parenDepth === 0) {
        return -1;
      }
    } else if (tok.type === 'punct' && tok.value === '{' && parenDepth === 1) {
      return k;
    }
  }
  return -1;
}

/**
 * Inspects a test(...) argument list for:
 *  1. node:test options object `{ skip: true }` / `{ todo: true }` at top-level call depth
 *  2. veridgerCase({ key: '...', name: '...', tags: ['...'] }, ...) SDK wrapper metadata
 */
function parseTestCallExtras(tokens, openParenIndex, callEndIndex) {
  const result = { key: null, name: null, tags: [], disabled: false };
  let parenDepth = 0;
  let braceDepth = 0;
  let argIndex = 0;

  for (let k = openParenIndex + 1; k < callEndIndex - 1; k++) {
    const tok = tokens[k];
    if (tok.type === 'punct') {
      if (tok.value === '(') parenDepth++;
      else if (tok.value === ')') parenDepth = Math.max(0, parenDepth - 1);
      else if (tok.value === '{') {
        if (parenDepth === 0 && braceDepth === 0 && argIndex === 1) {
          const objEnd = skipBalanced(tokens, k, '{', '}');
          const opts = parseSimpleObjectLiteral(tokens, k, objEnd);
          if (opts.skip === true || opts.todo === true || typeof opts.skip === 'string' || typeof opts.todo === 'string') {
            result.disabled = true;
          }
          k = objEnd - 1;
          continue;
        }
        braceDepth++;
      } else if (tok.value === '}') braceDepth = Math.max(0, braceDepth - 1);
      else if (tok.value === ',' && parenDepth === 0 && braceDepth === 0) {
        argIndex++;
      }
      continue;
    }
    if (parenDepth === 0 && braceDepth === 0 && tok.type === 'ident' && tok.value === 'veridgerCase') {
      const next = tokens[k + 1];
      const objStart = tokens[k + 2];
      if (next && next.type === 'punct' && next.value === '('
          && objStart && objStart.type === 'punct' && objStart.value === '{') {
        const objEnd = skipBalanced(tokens, k + 2, '{', '}');
        const meta = parseSimpleObjectLiteral(tokens, k + 2, objEnd);
        if (typeof meta.key === 'string' && meta.key.trim().length > 0) {
          result.key = meta.key.trim();
        }
        if (typeof meta.name === 'string' && meta.name.trim().length > 0) {
          result.name = meta.name.trim();
        }
        if (Array.isArray(meta.tags)) {
          result.tags = meta.tags;
        }
      }
    }
  }
  return result;
}

function parseSimpleObjectLiteral(tokens, openBraceIndex, endIndex) {
  const out = {};
  let k = openBraceIndex + 1;
  while (k < endIndex - 1) {
    const keyTok = tokens[k];
    if ((keyTok.type === 'ident' || keyTok.type === 'string')
        && k + 2 < endIndex - 1
        && tokens[k + 1].type === 'punct' && tokens[k + 1].value === ':') {
      const prop = keyTok.value;
      const valTok = tokens[k + 2];
      if (valTok.type === 'string') {
        out[prop] = valTok.value;
        k += 3;
      } else if (valTok.type === 'ident' && (valTok.value === 'true' || valTok.value === 'false')) {
        out[prop] = valTok.value === 'true';
        k += 3;
      } else if (valTok.type === 'punct' && valTok.value === '[') {
        const arrEnd = skipBalanced(tokens, k + 2, '[', ']');
        const items = [];
        for (let m = k + 3; m < arrEnd - 1; m++) {
          if (tokens[m].type === 'string' && tokens[m].value.trim().length > 0) {
            items.push(tokens[m].value.trim());
          }
        }
        out[prop] = items;
        k = arrEnd;
      } else {
        k += 3;
      }
      continue;
    }
    k++;
  }
  return out;
}

function collectFiles(inputs, extensions) {
  const found = [];
  for (const rawInput of inputs) {
    const resolved = path.resolve(rawInput);
    const stat = fs.lstatSync(resolved);
    if (stat.isSymbolicLink()) {
      throw new Error(`refusing to traverse symlink input: ${resolved}`);
    }
    if (stat.isFile()) {
      found.push(resolved);
    } else if (stat.isDirectory()) {
      walkDirectory(resolved, extensions, found);
    }
  }
  found.sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  return found;
}

function walkDirectory(dir, extensions, out) {
  const entries = fs.readdirSync(dir, { withFileTypes: true });
  entries.sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0));
  for (const entry of entries) {
    if (entry.isSymbolicLink()) {
      continue;
    }
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      if (!SKIPPED_DIRS.has(entry.name)) {
        walkDirectory(full, extensions, out);
      }
    } else if (entry.isFile() && matchesTestFileName(entry.name, extensions)) {
      out.push(full);
    }
  }
}

function matchesTestFileName(name, extensions) {
  for (const ext of extensions) {
    if (name.endsWith(`.test${ext}`) || name.endsWith(`.spec${ext}`)) {
      return true;
    }
  }
  return false;
}

function discoverFiles(fileInputs, options) {
  const opts = options || {};
  const framework = opts.framework || 'jest';
  const projectRoot = opts.projectRoot || process.cwd();
  const extensions = opts.extensions || ['.js', '.ts', '.jsx', '.tsx', '.mjs', '.cjs', '.mts', '.cts'];
  const files = collectFiles(fileInputs, extensions);
  const byKey = new Map();

  for (const file of files) {
    const source = fs.readFileSync(file, 'utf8');
    const discovered = discoverInSource(source, file, { framework, projectRoot });
    for (const item of discovered) {
      const existing = byKey.get(item.key);
      if (!existing) {
        if (byKey.size >= manifest.MAX_CASES) {
          throw new Error(`discovered test cases exceed limit ${manifest.MAX_CASES}`);
        }
        byKey.set(item.key, item);
      } else if (item.disabled && !existing.disabled) {
        existing.disabled = true;
      }
    }
  }
  return Array.from(byKey.values());
}

function writeDiscoveredManifest(fileInputs, options) {
  const opts = options || {};
  if (!opts.out) {
    throw new Error('--out=<file> is required');
  }
  const framework = opts.framework || 'jest';
  const tool = opts.tool || `veridger-${framework}-discover`;
  const toolVersion = opts.toolVersion || manifest.DEFAULT_TOOL_VERSION;
  const cases = discoverFiles(fileInputs, opts);
  const lines = [manifest.formatHeaderLine(tool, toolVersion)];
  for (const c of cases) {
    lines.push(manifest.formatCaseLine(c));
  }
  manifest.writeNdjsonAtomically(opts.out, lines);
  return cases.length;
}

function runCli(argv, defaultFramework) {
  let out = null;
  let projectRoot = process.cwd();
  let framework = defaultFramework || 'jest';
  let tool = null;
  let toolVersion = manifest.DEFAULT_TOOL_VERSION;
  let filesFrom = null;
  const inputs = [];

  for (const arg of argv) {
    if (arg.startsWith('--out=')) {
      out = arg.slice('--out='.length);
    } else if (arg.startsWith('--root=')) {
      projectRoot = path.resolve(arg.slice('--root='.length));
    } else if (arg.startsWith('--framework=')) {
      framework = arg.slice('--framework='.length);
    } else if (arg.startsWith('--tool=')) {
      tool = arg.slice('--tool='.length);
    } else if (arg.startsWith('--tool-version=')) {
      toolVersion = arg.slice('--tool-version='.length);
    } else if (arg.startsWith('--files-from=')) {
      filesFrom = arg.slice('--files-from='.length);
    } else if (arg.startsWith('--')) {
      throw new Error(`unknown option: ${arg}`);
    } else {
      inputs.push(arg);
    }
  }

  if (filesFrom) {
    const stat = fs.lstatSync(filesFrom);
    if (stat.isSymbolicLink() || !stat.isFile()) {
      throw new Error(`invalid --files-from path: ${filesFrom}`);
    }
    const content = fs.readFileSync(filesFrom, 'utf8');
    for (const line of content.split(/\r?\n/)) {
      const trimmed = line.trim();
      if (trimmed.length > 0) {
        inputs.push(trimmed);
      }
    }
  }

  if (inputs.length === 0) {
    throw new Error('at least one test file or directory is required');
  }
  return writeDiscoveredManifest(inputs, {
    out,
    projectRoot,
    framework,
    tool: tool || `veridger-${framework}-discover`,
    toolVersion
  });
}

module.exports = {
  discoverInSource,
  discoverFiles,
  writeDiscoveredManifest,
  runCli
};
