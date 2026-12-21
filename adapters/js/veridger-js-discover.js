// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const fs = require('fs');
const path = require('path');
const manifest = require('./veridger-manifest.js');
const sdk = require('./veridger-sdk.js');

const SUITE_NAMES = new Set(['describe', 'fdescribe', 'xdescribe', 'suite', 'context']);
const TEST_NAMES = new Set(['it', 'test', 'fit', 'xit', 'xtest']);
const DISABLED_CALLEES = new Set(['xdescribe', 'xit', 'xtest']);
const DISABLED_MODIFIERS = new Set(['skip', 'todo']);
const CHAIN_MODIFIERS = new Set([
  'skip', 'only', 'todo', 'each', 'for', 'concurrent', 'sequential',
  'shuffle', 'fails', 'skipIf', 'runIf', 'extend', 'scoped'
]);
const SKIPPED_DIRS = new Set(['.git', 'node_modules', 'dist', 'build', 'coverage', '.next', '.nuxt']);
const MAX_WALK_DEPTH = 64;
const MAX_TEMPLATE_DEPTH = 64;
const MAX_METADATA_FILE_BYTES = 2 * 1024 * 1024;

/** Gives the case the details that another declaration of the same test reference has and it lacks. */
function fillMissingDetails(existing, item) {
  for (const field of ['preconditions', 'steps', 'expectedResult', 'priority']) {
    if (!existing[field] && item[field]) existing[field] = item[field];
  }
}

function isIdentStart(ch) {
  return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || ch === '_' || ch === '$';
}

function isIdentPart(ch) {
  return isIdentStart(ch) || (ch >= '0' && ch <= '9');
}

function cleanDocComment(rawBody) {
  if (typeof rawBody !== 'string' || rawBody.trim().length === 0) {
    return null;
  }
  let out = '';
  for (const line of rawBody.split(/\r?\n/)) {
    let s = line.trim();
    while (s.startsWith('*')) {
      s = s.slice(1).trimStart();
    }
    if (s.startsWith('@')) {
      break;
    }
    if (s.length === 0) {
      if (out.length > 0 && out[out.length - 1] !== '\n') {
        out += '\n';
      }
      continue;
    }
    if (out.length > 0 && out[out.length - 1] !== '\n') {
      out += ' ';
    }
    out += s;
  }
  const cleaned = out.trim();
  return cleaned.length === 0 ? null : cleaned;
}

function tokenize(source, docsBeforeToken) {
  const tokens = [];
  const text = source && source.charCodeAt(0) === 0xFEFF ? source.slice(1) : (source || '');
  lex(text, 0, tokens, docsBeforeToken, false, 0);
  return tokens;
}

const CONTROL_KEYWORDS = new Set(['if', 'while', 'for', 'with']);
const EXPRESSION_KEYWORDS = new Set([
  'return', 'throw', 'case', 'in', 'of', 'typeof', 'void', 'delete', 'await', 'yield', 'new', 'instanceof', 'else', 'do'
]);

/** True when a '{' after these tokens opens an object literal (an expression), false when it opens a block or a body. */
function braceOpensExpression(tokens) {
  const n = tokens.length;
  if (n === 0) {
    return false;
  }
  const prev = tokens[n - 1];
  if (prev.type === 'punctuator') {
    if (prev.value === '>' && n >= 2 && tokens[n - 2].type === 'punctuator' && tokens[n - 2].value === '=') {
      return false;
    }
    return '(,=:[!&|?+-*%<>~^'.indexOf(prev.value) >= 0;
  }
  return prev.type === 'ident' && EXPRESSION_KEYWORDS.has(prev.value) && prev.value !== 'else' && prev.value !== 'do';
}

/**
 * Reads tokens from text[start] into tokens until the end, or, with stopAtBrace, until the '}' that closes a template
 * interpolation; answers the index after what it read. Every '}' and ')' token says whether it ends a block or the condition
 * of an if/while/for/with, after which a '/' starts a regular expression and not a division.
 */
function lex(text, start, tokens, docsBeforeToken, stopAtBrace, templateDepth) {
  const len = text.length;
  const braces = [];
  const parens = [];
  let i = start;

  while (i < len) {
    const ch = text[i];
    if (ch === ' ' || ch === '\t' || ch === '\r' || ch === '\n') {
      i++;
      continue;
    }
    if (ch === '/' && i + 1 < len && text[i + 1] === '/') {
      i += 2;
      while (i < len && text[i] !== '\n') {
        i++;
      }
      continue;
    }
    if (ch === '/' && i + 1 < len && text[i + 1] === '*') {
      const start = i;
      i += 2;
      while (i + 1 < len && !(text[i] === '*' && text[i + 1] === '/')) {
        i++;
      }
      const end = Math.min(len, i + 2);
      if (docsBeforeToken && text.startsWith('/**', start) && !text.startsWith('/**/', start) && end >= start + 5) {
        const cleaned = cleanDocComment(text.slice(start + 3, end - 2));
        if (cleaned !== null) {
          docsBeforeToken.set(tokens.length, cleaned);
        }
      }
      i = end;
      continue;
    }
    if (ch === '\'' || ch === '"') {
      const parsed = readQuotedString(text, i, ch);
      tokens.push({ type: 'string', value: parsed.value });
      i = parsed.next;
      continue;
    }
    if (ch === '`') {
      const parsed = readTemplateLiteral(text, i, templateDepth);
      tokens.push({ type: parsed.dynamic ? 'template' : 'string', value: parsed.value });
      i = parsed.next;
      continue;
    }
    if (isIdentStart(ch)) {
      const start = i;
      i++;
      while (i < len && isIdentPart(text[i])) {
        i++;
      }
      tokens.push({ type: 'ident', value: text.slice(start, i) });
      continue;
    }
    if (ch >= '0' && ch <= '9') {
      const start = i;
      i++;
      while (i < len && (isIdentPart(text[i]) || text[i] === '.')) {
        i++;
      }
      tokens.push({ type: 'number', value: text.slice(start, i) });
      continue;
    }
    if (ch === '/' && mayStartRegex(tokens)) {
      i = skipRegexLiteral(text, i);
      tokens.push({ type: 'regex', value: '' });
      continue;
    }
    if (ch === '{') {
      braces.push(!braceOpensExpression(tokens));
      tokens.push({ type: 'punctuator', value: ch });
      i++;
      continue;
    }
    if (ch === '}') {
      if (stopAtBrace && braces.length === 0) {
        return i + 1;
      }
      const closesBlock = braces.length > 0 ? braces.pop() : true;
      tokens.push({ type: 'punctuator', value: ch, closesBlock });
      i++;
      continue;
    }
    if (ch === '(') {
      const prev = tokens.length > 0 ? tokens[tokens.length - 1] : null;
      parens.push(Boolean(prev && prev.type === 'ident' && CONTROL_KEYWORDS.has(prev.value)));
      tokens.push({ type: 'punctuator', value: ch });
      i++;
      continue;
    }
    if (ch === ')') {
      tokens.push({ type: 'punctuator', value: ch, closesControl: parens.length > 0 ? parens.pop() : false });
      i++;
      continue;
    }
    if ('{}().,;[]:=!&|^~+-*%<>?'.indexOf(ch) >= 0) {
      tokens.push({ type: 'punctuator', value: ch });
      i++;
      continue;
    }
    i++;
  }
  return i;
}

/** True for a token after which an expression has a value, so that a following '/' divides it. */
function endsOperand(tok) {
  if (!tok) {
    return false;
  }
  if (tok.type === 'ident') {
    return !EXPRESSION_KEYWORDS.has(tok.value);
  }
  if (tok.type === 'punctuator') {
    return (tok.value === ')' && !tok.closesControl) || tok.value === ']' || (tok.value === '}' && !tok.closesBlock);
  }
  return true;
}

function mayStartRegex(tokens) {
  if (tokens.length === 0) {
    return true;
  }
  const n = tokens.length;
  const prev = tokens[n - 1];
  if (prev.type === 'punctuator') {
    if (prev.value === ')') {
      return Boolean(prev.closesControl);
    }
    if (prev.value === '}') {
      return Boolean(prev.closesBlock);
    }
    if ((prev.value === '+' || prev.value === '-') && n >= 3 && tokens[n - 2].type === 'punctuator'
        && tokens[n - 2].value === prev.value && endsOperand(tokens[n - 3])) {
      // x++ / y and x-- / y: a postfix operator leaves a value, so the '/' divides it
      return false;
    }
    return prev.value !== '.' && prev.value !== ']';
  }
  if (prev.type === 'ident') {
    return EXPRESSION_KEYWORDS.has(prev.value);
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

function isHex(text) {
  return text.length > 0 && /^[0-9a-fA-F]+$/.test(text);
}

/**
 * The value of the escape sequence whose backslash is at source[start - 1], as JavaScript gives it to the running test
 * (\n \r \t \b \f \v \0, \xHH, \uHHHH, \u{H...}, a line continuation, any other character as itself), with the index after it.
 */
function readEscape(source, start) {
  const len = source.length;
  const esc = source[start];
  const simple = { n: '\n', r: '\r', t: '\t', b: '\b', f: '\f', v: '\v' };
  if (Object.prototype.hasOwnProperty.call(simple, esc)) {
    return { text: simple[esc], next: start + 1 };
  }
  if (esc === '0' && !(start + 1 < len && source[start + 1] >= '0' && source[start + 1] <= '9')) {
    return { text: '\0', next: start + 1 };
  }
  if (esc === '\r') {
    return { text: '', next: start + 1 < len && source[start + 1] === '\n' ? start + 2 : start + 1 };
  }
  if (esc === '\n' || esc === '\u2028' || esc === '\u2029') {
    return { text: '', next: start + 1 };
  }
  if (esc === 'x' && isHex(source.slice(start + 1, start + 3)) && start + 3 <= len) {
    return { text: String.fromCharCode(parseInt(source.slice(start + 1, start + 3), 16)), next: start + 3 };
  }
  if (esc === 'u' && source[start + 1] === '{') {
    const close = source.indexOf('}', start + 2);
    const hex = close > 0 ? source.slice(start + 2, close) : '';
    if (isHex(hex) && hex.length <= 6 && parseInt(hex, 16) <= 0x10FFFF) {
      return { text: String.fromCodePoint(parseInt(hex, 16)), next: close + 1 };
    }
  } else if (esc === 'u' && start + 5 <= len && isHex(source.slice(start + 1, start + 5))
      && source.slice(start + 1, start + 5).length === 4) {
    return { text: String.fromCharCode(parseInt(source.slice(start + 1, start + 5), 16)), next: start + 5 };
  }
  return { text: esc, next: start + 1 };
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
      const escape = readEscape(source, i);
      out += escape.text;
      i = escape.next;
    } else {
      out += c;
    }
  }
  return { value: out, next: i };
}

/**
 * A template literal from its opening backtick at source[start]: its cooked value when it has no interpolation, with the index
 * after it. An interpolation is read with the lexer of the code, so a string, a regular expression or a nested template in it
 * ends where JavaScript ends it.
 */
function readTemplateLiteral(source, start, recursionDepth) {
  if (recursionDepth >= MAX_TEMPLATE_DEPTH) {
    throw new Error(`template literals are nested deeper than ${MAX_TEMPLATE_DEPTH}`);
  }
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
      const escape = readEscape(source, i);
      out += escape.text;
      i = escape.next;
      continue;
    }
    if (c === '$' && i < len && source[i] === '{') {
      dynamic = true;
      i = lex(source, i + 1, [], null, true, recursionDepth + 1);
      continue;
    }
    if (c === '\r') {
      // a template keeps a line break as LF, whichever the file uses
      out += '\n';
      if (i < len && source[i] === '\n') {
        i++;
      }
      continue;
    }
    out += c;
  }
  return { value: out, dynamic, next: i };
}

function matchingClose(openChar) {
  if (openChar === '(') return ')';
  if (openChar === '[') return ']';
  return '}';
}

function skipBalanced(tokens, index, openChar, closeChar) {
  let depth = 0;
  let i = index;
  while (i < tokens.length) {
    const tok = tokens[i];
    if (tok.type === 'punctuator' && tok.value === openChar) {
      depth++;
    } else if (tok.type === 'punctuator' && tok.value === closeChar) {
      depth--;
      if (depth === 0) {
        return i + 1;
      }
    }
    i++;
  }
  return i;
}

function isTruthyOption(value) {
  return value === true || (typeof value === 'string' && value.length > 0);
}

/**
 * A string literal in one or more pairs of parentheses starting at tokens[index] ('(' ... ')'), as { value, end } where end is
 * the index after the last ')'; null for anything else (a call, an operator, an empty pair).
 */
function parenthesizedString(tokens, index) {
  let open = 0;
  let k = index;
  while (k < tokens.length && tokens[k].type === 'punctuator' && tokens[k].value === '(') {
    open++;
    k++;
  }
  if (open === 0 || k >= tokens.length || tokens[k].type !== 'string') {
    return null;
  }
  const value = tokens[k].value;
  k++;
  for (let closed = 0; closed < open; closed++, k++) {
    if (k >= tokens.length || tokens[k].type !== 'punctuator' || tokens[k].value !== ')') {
      return null;
    }
  }
  return { value, end: k };
}

function isModuleImportTarget(tokens, stringIndex) {
  if (stringIndex <= 0) {
    return false;
  }
  const prev = tokens[stringIndex - 1];
  if (prev.type === 'ident' && (prev.value === 'from' || prev.value === 'import')) {
    return true;
  }
  if (stringIndex >= 2 && prev.type === 'punctuator' && prev.value === '(') {
    const caller = tokens[stringIndex - 2];
    if (caller.type === 'ident' && (caller.value === 'require' || caller.value === 'import')) {
      return true;
    }
  }
  return false;
}

function detectFrameworkFromTokens(tokens, fallback) {
  for (let i = 0; i < tokens.length; i++) {
    const tok = tokens[i];
    if (tok.type === 'string' && isModuleImportTarget(tokens, i)) {
      if (tok.value === 'vitest' || tok.value.startsWith('vitest/')) {
        return 'vitest';
      }
      if (tok.value === 'node:test') {
        return 'node-test';
      }
    }
  }
  return fallback || 'jest';
}

function splitTopLevelArgs(tokens, openParenIndex, callEndIndex) {
  const args = [];
  let parenDepth = 0;
  let braceDepth = 0;
  let bracketDepth = 0;
  let start = openParenIndex + 1;
  const limit = Math.max(start, callEndIndex - 1);
  for (let k = start; k < limit; k++) {
    const tok = tokens[k];
    if (tok.type === 'punctuator') {
      if (tok.value === '(') parenDepth++;
      else if (tok.value === ')') parenDepth = Math.max(0, parenDepth - 1);
      else if (tok.value === '{') braceDepth++;
      else if (tok.value === '}') braceDepth = Math.max(0, braceDepth - 1);
      else if (tok.value === '[') bracketDepth++;
      else if (tok.value === ']') bracketDepth = Math.max(0, bracketDepth - 1);
      else if (tok.value === ',' && parenDepth === 0 && braceDepth === 0 && bracketDepth === 0) {
        args.push({ start, end: k });
        start = k + 1;
      }
    }
  }
  if (start < limit) {
    args.push({ start, end: limit });
  }
  return args;
}

function findNextPropertyComma(tokens, start, limit) {
  let parenDepth = 0;
  let braceDepth = 0;
  let bracketDepth = 0;
  for (let k = start; k < limit; k++) {
    const tok = tokens[k];
    if (tok.type === 'punctuator') {
      if (tok.value === '(') parenDepth++;
      else if (tok.value === ')') parenDepth = Math.max(0, parenDepth - 1);
      else if (tok.value === '{') braceDepth++;
      else if (tok.value === '}') braceDepth = Math.max(0, braceDepth - 1);
      else if (tok.value === '[') bracketDepth++;
      else if (tok.value === ']') bracketDepth = Math.max(0, bracketDepth - 1);
      else if (tok.value === ',' && parenDepth === 0 && braceDepth === 0 && bracketDepth === 0) {
        return k;
      }
    }
  }
  return limit;
}

function parseSimpleObjectLiteral(tokens, openBraceIndex, endIndex, options) {
  const strictMeta = Boolean(options && options.strictVeridgerCase);
  const out = {};
  const seenKeys = [];
  let k = openBraceIndex + 1;
  const limit = endIndex - 1;
  while (k < limit) {
    const keyTok = tokens[k];
    if (strictMeta && keyTok.type === 'punctuator' && keyTok.value === '.'
        && k + 2 < limit
        && tokens[k + 1].type === 'punctuator' && tokens[k + 1].value === '.'
        && tokens[k + 2].type === 'punctuator' && tokens[k + 2].value === '.') {
      throw new TypeError('veridgerCase: object spread (...) is not supported in static metadata literals');
    }
    if (strictMeta && keyTok.type === 'punctuator' && keyTok.value === '[') {
      throw new TypeError('veridgerCase: computed keys are not supported in static metadata literals');
    }
    if ((keyTok.type === 'ident' || keyTok.type === 'string')
        && k + 2 < limit
        && tokens[k + 1].type === 'punctuator' && tokens[k + 1].value === ':') {
      const prop = keyTok.value;
      seenKeys.push(prop);
      const valStart = k + 2;
      const valEnd = findNextPropertyComma(tokens, valStart, limit);
      const valTok = tokens[valStart];
      if (valEnd === valStart + 1 && valTok.type === 'string') {
        out[prop] = strictMeta && prop === 'tags' ? [valTok.value] : valTok.value;
      } else if (valEnd === valStart + 1 && valTok.type === 'ident'
          && (valTok.value === 'true' || valTok.value === 'false') && !strictMeta) {
        out[prop] = valTok.value === 'true';
      } else if (strictMeta && valEnd === valStart + 1 && valTok.type === 'ident'
          && (valTok.value === 'null' || valTok.value === 'undefined')) {
        // an absent value, as the SDK reads it
      } else if (valTok.type === 'punctuator' && valTok.value === '[') {
        const arrEnd = skipBalanced(tokens, valStart, '[', ']');
        if (strictMeta && (prop !== 'tags' || arrEnd !== valEnd)) {
          throw new TypeError(`veridgerCase: the value of '${prop}' must be a string literal`);
        }
        if (arrEnd <= valEnd) {
          const items = [];
          let m = valStart + 1;
          while (m < arrEnd - 1) {
            const elem = tokens[m];
            const wrapped = strictMeta ? parenthesizedString(tokens, m) : null;
            if (wrapped) {
              // ('p') is the string literal 'p' in parentheses: the value the test gets at run time
              if (wrapped.value.trim().length > 0) {
                items.push(wrapped.value.trim());
              }
              m = wrapped.end;
              continue;
            }
            if (strictMeta && !(elem.type === 'string' || (elem.type === 'punctuator' && elem.value === ','))) {
              throw new TypeError("veridgerCase: 'tags' must list string literals only");
            }
            if (elem.type === 'punctuator' && (elem.value === '{' || elem.value === '[' || elem.value === '(')) {
              m = skipBalanced(tokens, m, elem.value, matchingClose(elem.value));
              continue;
            }
            if (elem.type === 'string' && elem.value.trim().length > 0) {
              items.push(elem.value.trim());
            }
            m++;
          }
          out[prop] = items;
        }
      } else if (strictMeta) {
        // a variable, a call or an expression is known only when the test runs, so discovery cannot write it
        throw new TypeError(`veridgerCase: the value of '${prop}' must be a string literal`);
      }
      k = valEnd + 1;
      continue;
    }
    if (strictMeta && keyTok.type === 'ident') {
      sdk.validateMetaKeys([keyTok.value], null);
      throw new TypeError(`veridgerCase: '${keyTok.value}' must be written as a key with a string literal value`);
    }
    k = findNextPropertyComma(tokens, k, limit) + 1;
  }
  if (strictMeta) {
    sdk.validateMetaKeys(seenKeys, null);
  }
  return out;
}

function parseSuiteCall(tokens, openParenIndex) {
  const callEnd = skipBalanced(tokens, openParenIndex, '(', ')');
  const args = splitTopLevelArgs(tokens, openParenIndex, callEnd);
  let optionsDisabled = false;
  for (let idx = 1; idx < args.length; idx++) {
    const arg = args[idx];
    if (arg.start >= arg.end) {
      continue;
    }
    const first = tokens[arg.start];
    if (idx === 1 && first.type === 'punctuator' && first.value === '{') {
      const objEnd = skipBalanced(tokens, arg.start, '{', '}');
      // only an object literal that is the whole argument is the options object of the runner
      if (objEnd === arg.end) {
        const opts = parseSimpleObjectLiteral(tokens, arg.start, objEnd);
        if (isTruthyOption(opts.skip) || isTruthyOption(opts.todo)) {
          optionsDisabled = true;
        }
      }
      continue;
    }
    const cb = extractCallbackInfo(tokens, arg.start, arg.end);
    if (cb && cb.bodyOpenBrace >= 0) {
      return { bodyOpenBrace: cb.bodyOpenBrace, expressionStart: -1, expressionEnd: -1, optionsDisabled };
    }
    if (cb && cb.expressionStart >= 0) {
      return { bodyOpenBrace: -1, expressionStart: cb.expressionStart, expressionEnd: cb.expressionEnd, optionsDisabled };
    }
  }
  return { bodyOpenBrace: -1, expressionStart: -1, expressionEnd: -1, optionsDisabled };
}

/**
 * The callback in tokens[start, end): its first parameter and either its block body (bodyOpenBrace, bodyEnd) or, for an arrow
 * with an expression body, the range of that expression (expressionStart, expressionEnd); null when the argument is no function.
 */
function extractCallbackInfo(tokens, start, end) {
  if (start >= end) {
    return null;
  }
  let k = start;
  if (tokens[k].type === 'ident' && tokens[k].value === 'async') {
    k++;
    if (k >= end) {
      return null;
    }
  }
  // function [name](param, ...) { ... }
  if (tokens[k].type === 'ident' && tokens[k].value === 'function') {
    k++;
    if (k < end && tokens[k].type === 'punctuator' && tokens[k].value === '*') {
      k++;
    }
    if (k < end && tokens[k].type === 'ident') {
      k++;
    }
    if (k < end && tokens[k].type === 'punctuator' && tokens[k].value === '(') {
      const param = (k + 1 < end && tokens[k + 1].type === 'ident') ? tokens[k + 1].value : null;
      const afterParams = skipBalanced(tokens, k, '(', ')');
      for (let m = afterParams; m < end; m++) {
        if (tokens[m].type === 'punctuator' && tokens[m].value === '{') {
          return { param, bodyOpenBrace: m, bodyEnd: skipBalanced(tokens, m, '{', '}') };
        }
      }
    }
    return null;
  }
  // (param, ...) => { ... }
  if (tokens[k].type === 'punctuator' && tokens[k].value === '(') {
    const param = (k + 1 < end && tokens[k + 1].type === 'ident') ? tokens[k + 1].value : null;
    const afterParams = skipBalanced(tokens, k, '(', ')');
    for (let m = afterParams; m + 1 < end; m++) {
      if (tokens[m].type === 'punctuator' && tokens[m].value === '='
          && tokens[m + 1].type === 'punctuator' && tokens[m + 1].value === '>') {
        const bodyIdx = m + 2;
        if (bodyIdx < end && tokens[bodyIdx].type === 'punctuator' && tokens[bodyIdx].value === '{') {
          return { param, bodyOpenBrace: bodyIdx, bodyEnd: skipBalanced(tokens, bodyIdx, '{', '}') };
        }
        return { param, bodyOpenBrace: -1, bodyEnd: -1, expressionStart: bodyIdx < end ? bodyIdx : -1, expressionEnd: end };
      }
    }
    return null;
  }
  // param => { ... }
  if (tokens[k].type === 'ident' && k + 2 < end
      && tokens[k + 1].type === 'punctuator' && tokens[k + 1].value === '='
      && tokens[k + 2].type === 'punctuator' && tokens[k + 2].value === '>') {
    const param = tokens[k].value;
    const bodyIdx = k + 3;
    if (bodyIdx < end && tokens[bodyIdx].type === 'punctuator' && tokens[bodyIdx].value === '{') {
      return { param, bodyOpenBrace: bodyIdx, bodyEnd: skipBalanced(tokens, bodyIdx, '{', '}') };
    }
    return { param, bodyOpenBrace: -1, bodyEnd: -1, expressionStart: bodyIdx < end ? bodyIdx : -1, expressionEnd: end };
  }
  return null;
}

function nonBlankStringProp(obj, prop, fallback) {
  if (typeof obj[prop] === 'string' && obj[prop].trim().length > 0) {
    return obj[prop].trim();
  }
  return fallback;
}

/**
 * Inspects a test(...) argument list for:
 *  1. node:test options object `{ skip: true }` / `{ todo: true }` ONLY when arg 1 begins with `{`
 *  2. veridgerCase({ kind, testRef, title, purpose, preconditions, steps, expectedResult, priority, tags }, callback)
 *  3. callback parameter and body range for node:test nested subtests (`t.test(...)`)
 */
function parseTestCallExtras(tokens, openParenIndex, callEndIndex) {
  const result = {
    kind: null,
    testRef: null,
    title: null,
    purpose: null,
    preconditions: null,
    steps: null,
    expectedResult: null,
    priority: null,
    tags: [],
    disabled: false,
    callbackParam: null,
    callbackBodyOpenBrace: -1,
    callbackBodyEnd: -1
  };
  const args = splitTopLevelArgs(tokens, openParenIndex, callEndIndex);

  for (let idx = 1; idx < args.length; idx++) {
    const arg = args[idx];
    if (arg.start >= arg.end) {
      continue;
    }
    const first = tokens[arg.start];
    if (idx === 1 && first.type === 'punctuator' && first.value === '{') {
      const objEnd = skipBalanced(tokens, arg.start, '{', '}');
      // only an object literal that is the whole argument is the options object of the runner
      if (objEnd === arg.end) {
        const opts = parseSimpleObjectLiteral(tokens, arg.start, objEnd);
        if (isTruthyOption(opts.skip) || isTruthyOption(opts.todo)) {
          result.disabled = true;
        }
      }
      continue;
    }
    // Check veridgerCase({ ... }, cb) or sdk.veridgerCase({ ... }, cb)
    let vcIdx = -1;
    if (first.type === 'ident' && first.value === 'veridgerCase') {
      vcIdx = arg.start;
    } else if (arg.start + 2 < arg.end
        && first.type === 'ident'
        && tokens[arg.start + 1].type === 'punctuator' && tokens[arg.start + 1].value === '.'
        && tokens[arg.start + 2].type === 'ident' && tokens[arg.start + 2].value === 'veridgerCase') {
      vcIdx = arg.start + 2;
    }
    if (vcIdx >= 0 && vcIdx + 1 < arg.end
        && tokens[vcIdx + 1].type === 'punctuator' && tokens[vcIdx + 1].value === '(') {
      const vcEnd = skipBalanced(tokens, vcIdx + 1, '(', ')');
      const vcArgs = splitTopLevelArgs(tokens, vcIdx + 1, vcEnd);
      const literal = vcArgs.length >= 1 && vcArgs[0].start < vcArgs[0].end
          && tokens[vcArgs[0].start].type === 'punctuator' && tokens[vcArgs[0].start].value === '{'
          && skipBalanced(tokens, vcArgs[0].start, '{', '}') === vcArgs[0].end;
      if (!literal) {
        // metadata held in a variable is known only when the test runs: the manifest, the reporters and tests-scan
        // read the source, so they would all lose it without a word
        throw new TypeError('veridgerCase: the metadata must be an object literal written in the call');
      }
      {
        const objEnd = skipBalanced(tokens, vcArgs[0].start, '{', '}');
        const meta = parseSimpleObjectLiteral(tokens, vcArgs[0].start, objEnd, { strictVeridgerCase: true });
        result.kind = nonBlankStringProp(meta, 'kind', result.kind);
        result.testRef = nonBlankStringProp(meta, 'testRef', result.testRef);
        result.title = nonBlankStringProp(meta, 'title', result.title);
        result.purpose = nonBlankStringProp(meta, 'purpose', result.purpose);
        result.preconditions = nonBlankStringProp(meta, 'preconditions', result.preconditions);
        result.steps = nonBlankStringProp(meta, 'steps', result.steps);
        result.expectedResult = nonBlankStringProp(meta, 'expectedResult', result.expectedResult);
        result.priority = nonBlankStringProp(meta, 'priority', result.priority);
        if (Array.isArray(meta.tags)) {
          result.tags = meta.tags;
        }
      }
      if (vcArgs.length >= 2) {
        const cb = extractCallbackInfo(tokens, vcArgs[1].start, vcArgs[1].end);
        if (cb && cb.bodyOpenBrace >= 0) {
          result.callbackParam = cb.param;
          result.callbackBodyOpenBrace = cb.bodyOpenBrace;
          result.callbackBodyEnd = cb.bodyEnd;
        }
      }
      continue;
    }
    const cb = extractCallbackInfo(tokens, arg.start, arg.end);
    if (cb && cb.bodyOpenBrace >= 0 && result.callbackBodyOpenBrace < 0) {
      result.callbackParam = cb.param;
      result.callbackBodyOpenBrace = cb.bodyOpenBrace;
      result.callbackBodyEnd = cb.bodyEnd;
    }
  }
  return result;
}

const CALL_PREFIX_KEYWORDS = new Set(['await', 'void', 'return', 'export', 'default']);

/**
 * The JSDoc comment of the statement that starts with the call head at tokens[headIdx]: the one written right before it, or
 * before the keywords that may open the statement (await, return ...). A comment further up belongs to another statement, even
 * one that ends without a semicolon.
 */
function docOfCall(docsBeforeToken, tokens, headIdx, startIdx) {
  if (!docsBeforeToken) {
    return null;
  }
  let k = headIdx;
  while (!docsBeforeToken.has(k) && k > startIdx && tokens[k - 1].type === 'ident' && CALL_PREFIX_KEYWORDS.has(tokens[k - 1].value)) {
    k--;
  }
  return docsBeforeToken.get(k) || null;
}

/**
 * The index after the TypeScript type arguments `<...>` that start at tokens[j] when a call '(' follows them (it.each<Row>(...));
 * j itself for anything else. The '>' of an arrow '=>' in a type does not close them.
 */
function skipTypeArguments(tokens, j, endIdx) {
  if (j >= endIdx || tokens[j].type !== 'punctuator' || tokens[j].value !== '<') {
    return j;
  }
  let depth = 0;
  for (let k = j; k < endIdx; k++) {
    const tok = tokens[k];
    if (tok.type !== 'punctuator') {
      continue;
    }
    if (tok.value === '<') {
      depth++;
    } else if (tok.value === '>' && !(k > j && tokens[k - 1].type === 'punctuator' && tokens[k - 1].value === '=')) {
      depth--;
      if (depth === 0) {
        const next = k + 1;
        return next < endIdx && tokens[next].type === 'punctuator' && tokens[next].value === '(' ? next : j;
      }
    } else if (tok.value === ';' || tok.value === '{' || tok.value === '}') {
      return j;
    }
  }
  return j;
}

function scanTokenRange(tokens, docsBeforeToken, startIdx, endIdx, suiteStack, subtestReceiver, ctx, outCases) {
  let braceDepth = 0;
  let i = startIdx;
  const baseSuiteCount = suiteStack.length;

  while (i < endIdx) {
    const tok = tokens[i];
    if (tok.type === 'punctuator' && tok.value === '{') {
      braceDepth++;
      i++;
      continue;
    }
    if (tok.type === 'punctuator' && tok.value === '}') {
      braceDepth = Math.max(0, braceDepth - 1);
      while (suiteStack.length > baseSuiteCount && braceDepth < suiteStack[suiteStack.length - 1].bodyDepth) {
        suiteStack.pop();
      }
      i++;
      continue;
    }

    let matched = false;
    let isSuite = false;
    let disabled = false;
    let each = false;

    if (subtestReceiver) {
      const hasReceiver = i >= startIdx + 2
        && tokens[i - 2].type === 'ident' && tokens[i - 2].value === subtestReceiver
        && tokens[i - 1].type === 'punctuator' && tokens[i - 1].value === '.'
        && tok.type === 'ident' && tok.value === 'test';
      const receiverIsProperty = i >= startIdx + 3
        && tokens[i - 3].type === 'punctuator' && tokens[i - 3].value === '.';
      if (hasReceiver && !receiverIsProperty) {
        matched = true;
        isSuite = false;
      }
    } else {
      const prev = i > startIdx ? tokens[i - 1] : null;
      const isPropertyAccess = prev && prev.type === 'punctuator' && prev.value === '.';
      if (!isPropertyAccess && tok.type === 'ident' && (SUITE_NAMES.has(tok.value) || TEST_NAMES.has(tok.value))) {
        matched = true;
        isSuite = SUITE_NAMES.has(tok.value);
        disabled = DISABLED_CALLEES.has(tok.value);
      }
    }

    if (matched) {
      const pendingDoc = docOfCall(docsBeforeToken, tokens, subtestReceiver ? i - 2 : i, startIdx);
      let j = skipTypeArguments(tokens, i + 1, endIdx);
      while (j + 1 < endIdx && tokens[j].type === 'punctuator' && tokens[j].value === '.'
             && tokens[j + 1].type === 'ident' && CHAIN_MODIFIERS.has(tokens[j + 1].value)) {
        const mod = tokens[j + 1].value;
        if (DISABLED_MODIFIERS.has(mod)) {
          disabled = true;
        }
        if (mod === 'each' || mod === 'for') {
          each = true;
        }
        j = skipTypeArguments(tokens, j + 2, endIdx);
        if ((mod === 'each' || mod === 'for' || mod === 'skipIf' || mod === 'runIf')
            && j < endIdx && tokens[j].type === 'punctuator' && tokens[j].value === '(') {
          j = skipBalanced(tokens, j, '(', ')');
        } else if (mod === 'each' && j < endIdx && (tokens[j].type === 'string' || tokens[j].type === 'template')) {
          j++;
        }
      }

      if (j < endIdx && tokens[j].type === 'punctuator' && tokens[j].value === '(') {
        const titleTok = tokens[j + 1];
        if (titleTok && titleTok.type === 'string' && titleTok.value.trim().length > 0) {
          const title = titleTok.value.trim();
          const inheritedDisabled = disabled || suiteStack.some((s) => s.disabled);
          if (isSuite) {
            const suiteInfo = parseSuiteCall(tokens, j);
            const frame = { title, disabled: inheritedDisabled || suiteInfo.optionsDisabled, tags: [], each };
            if (suiteInfo.bodyOpenBrace >= 0 && suiteInfo.bodyOpenBrace < endIdx) {
              suiteStack.push({ ...frame, bodyDepth: braceDepth + 1 });
              i = suiteInfo.bodyOpenBrace;
              continue;
            }
            if (suiteInfo.expressionStart >= 0 && suiteInfo.expressionEnd <= endIdx) {
              // describe('S', () => it('x', ...)): the tests of an expression body belong to the suite as well
              suiteStack.push({ ...frame, bodyDepth: -1 });
              scanTokenRange(tokens, docsBeforeToken, suiteInfo.expressionStart, suiteInfo.expressionEnd, suiteStack, null,
                ctx, outCases);
              suiteStack.pop();
              i = skipBalanced(tokens, j, '(', ')');
              continue;
            }
          } else {
            const callEnd = skipBalanced(tokens, j, '(', ')');
            const extra = parseTestCallExtras(tokens, j, callEnd);
            const inheritedTags = [];
            for (const frame of suiteStack) {
              if (frame.tags && frame.tags.length > 0) {
                inheritedTags.push(...frame.tags);
              }
            }
            const combinedTags = [...inheritedTags, ...extra.tags];
            const effectiveDisabled = inheritedDisabled || extra.disabled;

            if (extra.callbackParam && extra.callbackBodyOpenBrace >= 0 && extra.callbackBodyEnd <= callEnd) {
              const nestedCases = [];
              suiteStack.push({
                title,
                disabled: effectiveDisabled,
                tags: extra.tags,
                each,
                bodyDepth: -1
              });
              scanTokenRange(
                tokens,
                docsBeforeToken,
                extra.callbackBodyOpenBrace + 1,
                extra.callbackBodyEnd - 1,
                suiteStack,
                extra.callbackParam,
                ctx,
                nestedCases
              );
              suiteStack.pop();
              if (nestedCases.length > 0) {
                outCases.push(...nestedCases);
                i = callEnd;
                continue;
              }
            }

            // a name that holds a ledger ID is masked, as every reporter masks it, so one test never voids the file
            const defaultRef = manifest.normalizeDerivedTestRef(
              [...suiteStack.map((s) => s.title), title].join(' '), ctx.relPath);
            const finalTestRef = extra.testRef ? manifest.normalizeTestRef(extra.testRef) : defaultRef;
            const finalCaseKind = ctx.kinds.resolve(extra.kind, ctx.relPath);
            const finalTitle = extra.title || title;
            const finalPurpose = extra.purpose || pendingDoc || finalTitle;
            const finalPriority = extra.priority ? manifest.normalizePriority(extra.priority) : null;
            const finalTags = manifest.normalizeTags(combinedTags);
            const entry = {
              caseKind: finalCaseKind,
              testRef: finalTestRef,
              title: finalTitle,
              purpose: finalPurpose,
              preconditions: extra.preconditions,
              steps: extra.steps,
              expectedResult: extra.expectedResult,
              priority: finalPriority,
              framework: ctx.framework,
              path: ctx.relPath,
              tags: finalTags,
              disabled: effectiveDisabled
            };
            if (ctx.includeMeta) {
              entry._defaultFullName = defaultRef;
              // A .each/.for test (or one inside a .each/.for suite) runs once per row under a formatted name; its
              // runs fold into the case of the template name, which is the one static discovery writes.
              entry._template = each || suiteStack.some((s) => s.each) ? entry._defaultFullName : null;
              // the fixed text of the titles from the first .each/.for on: the names above it are the same for every
              // test of the suite, so they tell no row from an unrelated test
              const firstEach = suiteStack.findIndex((s) => s.each);
              const formatted = firstEach >= 0 ? [...suiteStack.slice(firstEach).map((s) => s.title), title] : [title];
              entry._templateLiteral = entry._template ? templateLiteralLength(formatted.join(' ')) : 0;
              entry._customKind = extra.kind ? manifest.normalizeCaseKind(extra.kind) : null;
              entry._customTestRef = extra.testRef ? manifest.normalizeTestRef(extra.testRef) : null;
              entry._customTitle = extra.title || null;
              entry._customPurpose = extra.purpose || pendingDoc || null;
            }
            outCases.push(entry);
            i = callEnd;
            continue;
          }
        }
      }
    }
    i++;
  }
}

/**
 * The fixed texts of a `.each`/`.for` title between its placeholders: printf placeholders (%s %d %i %f %j %o %p %#) and
 * `$name` stand for any text, `%%` for one '%'.
 */
function templateSegments(template) {
  const segments = [];
  let current = '';
  for (let k = 0; k < template.length; k++) {
    const c = template[k];
    const next = template[k + 1];
    if (c === '%' && next === '%') {
      current += '%';
      k++;
    } else if (c === '%' && next !== undefined && 'sdifjop#'.includes(next)) {
      segments.push(current);
      current = '';
      k++;
    } else if (c === '$' && next !== undefined && /[A-Za-z_]/.test(next)) {
      segments.push(current);
      current = '';
      k++;
      while (k + 1 < template.length && /[A-Za-z0-9_.]/.test(template[k + 1])) {
        k++;
      }
    } else {
      current += c;
    }
  }
  segments.push(current);
  return segments;
}

/**
 * The matcher of a `.each`/`.for` title: test(name) is true when the name is the title with any text for each placeholder.
 * It finds the fixed texts in order, each at its first place after the one before (which is enough for placeholders that
 * match any text), so a name is checked in time linear in its length for each fixed text, never by backtracking.
 */
function templatePattern(template) {
  const segments = templateSegments(template);
  return {
    test(name) {
      if (typeof name !== 'string') {
        return false;
      }
      const head = segments[0];
      if (segments.length === 1) {
        return name === head;
      }
      const tail = segments[segments.length - 1];
      if (name.length < head.length + tail.length || !name.startsWith(head) || !name.endsWith(tail)) {
        return false;
      }
      let from = head.length;
      const limit = name.length - tail.length;
      for (let s = 1; s < segments.length - 1; s++) {
        const at = name.indexOf(segments[s], from);
        if (at < 0 || at + segments[s].length > limit) {
          return false;
        }
        from = at + segments[s].length;
      }
      return true;
    }
  };
}

/**
 * The metadata of the cases of one file by default name. A runtime name of a `.each`/`.for` row is not a key; `get`
 * finds the template it was formatted from and answers with its metadata and the template name as the testRef, so
 * every row folds into the one case that static discovery writes.
 */
class CaseMetadataMap extends Map {
  constructor() {
    super();
    this._templates = [];
    this._names = new Set();
  }

  addTemplate(name, literal) {
    if (!this._templates.some((t) => t.name === name)) {
      this._templates.push({ name, pattern: templatePattern(name), literal });
    }
  }

  /** A test the source names as it is: its runtime name is its own, never a row of a template it happens to match. */
  addName(name) {
    this._names.add(name);
  }

  /** Returns the metadata stored strictly under `key`, without matching `.each`/`.for` templates. */
  getExact(key) {
    return super.get(key);
  }

  get(key) {
    const exact = super.get(key);
    if (exact !== undefined || typeof key !== 'string' || this._names.has(key)) {
      return exact;
    }
    // the template with the most fixed text wins; a template of placeholders alone, or a tie, names nothing for sure
    const matches = this._templates.filter((t) => t.literal > 0 && t.pattern.test(key))
      .sort((a, b) => b.literal - a.literal);
    if (matches.length === 0 || (matches.length > 1 && matches[0].literal === matches[1].literal)) {
      return undefined;
    }
    const template = matches[0];
    const meta = super.get(template.name) || { tags: [] };
    return { ...meta, testRef: meta.testRef || template.name };
  }
}

/** The number of characters of a `.each`/`.for` title that are not placeholders. */
function templateLiteralLength(template) {
  return template.replace(/%[sdifjop#]|\$[A-Za-z_][A-Za-z0-9_.]*/g, '').replace(/\s+/g, '').length;
}

function discoverInSource(source, filePath, options) {
  const opts = options || {};
  const projectRoot = opts.projectRoot || process.cwd();
  const relPath = manifest.sanitizePath(filePath, projectRoot);
  const docsBeforeToken = new Map();
  const tokens = tokenize(source, docsBeforeToken);
  const framework = opts.framework || detectFrameworkFromTokens(tokens, 'jest');
  const kinds = opts.kinds || manifest.loadTestKindMap(projectRoot);
  const cases = [];
  scanTokenRange(
    tokens,
    docsBeforeToken,
    0,
    tokens.length,
    [],
    null,
    { framework, kinds, relPath, includeMeta: Boolean(opts.includeMeta) },
    cases
  );
  return cases;
}

/**
 * Safely reads a single local test source file, rejecting symlinks, junctions, UNC/device paths,
 * and files larger than 2 MiB. Returns a Map from normalized default full title to
 * `veridgerCase` / JSDoc metadata (`{ kind, testRef, title, purpose, preconditions, steps, expectedResult, priority, tags }`).
 * Returns an empty Map only when no file is there (a runner may name a synthetic path); a path that is unsafe, reached
 * through a link, not a plain file, too large, unreadable or with invalid metadata throws, so a reporter never writes
 * cases that silently lost what their source declares.
 */
function loadFileCaseMetadata(filePath, options) {
  const empty = new Map();
  if (typeof filePath !== 'string' || filePath.trim().length === 0) {
    return empty;
  }
  const opts = options || {};
  const projectRoot = opts.projectRoot || process.cwd();
  let candidate = filePath.trim();
  if (!path.isAbsolute(candidate)) {
    candidate = path.resolve(projectRoot, candidate);
  }
  const resolved = manifest.validateSafePath(candidate, 'source file path');
  manifest.rejectLinksAlongPath(resolved);
  let source;
  try {
    source = new TextDecoder('utf-8', { fatal: true })
      .decode(manifest.readPlainFileSync(resolved, MAX_METADATA_FILE_BYTES));
  } catch (unreadable) {
    if (unreadable && unreadable.code === 'ENOENT') {
      return empty;
    }
    throw new Error(`cannot read the test metadata of ${resolved}: ${unreadable && unreadable.message}`, { cause: unreadable });
  }
  const discovered = discoverInSource(source, resolved, {
    framework: opts.framework,
    kinds: opts.kinds,
    projectRoot,
    includeMeta: true
  });
  const byDefaultTitle = new CaseMetadataMap();
  for (const item of discovered) {
    if (!item._defaultFullName) {
      continue;
    }
    if (item._template) {
      byDefaultTitle.addTemplate(item._template, item._templateLiteral);
    } else {
      byDefaultTitle.addName(item._defaultFullName);
    }
    const hasOverride = item._customKind !== null
      || item._customTestRef !== null
      || item._customTitle !== null
      || item._customPurpose !== null
      || item.preconditions !== null
      || item.steps !== null
      || item.expectedResult !== null
      || item.priority !== null
      || (item.tags && item.tags.length > 0);
    if (!hasOverride) {
      continue;
    }
    const existing = byDefaultTitle.getExact(item._defaultFullName);
    if (!existing) {
      byDefaultTitle.set(item._defaultFullName, {
        kind: item._customKind,
        testRef: item._customTestRef,
        title: item._customTitle,
        purpose: item._customPurpose,
        preconditions: item.preconditions,
        steps: item.steps,
        expectedResult: item.expectedResult,
        priority: item.priority,
        tags: item.tags || []
      });
    } else {
      existing.tags = manifest.normalizeTags([...existing.tags, ...(item.tags || [])]);
      if (!existing.kind && item._customKind) existing.kind = item._customKind;
      if (!existing.testRef && item._customTestRef) existing.testRef = item._customTestRef;
      if (!existing.title && item._customTitle) existing.title = item._customTitle;
      if (!existing.purpose && item._customPurpose) existing.purpose = item._customPurpose;
      fillMissingDetails(existing, item);
    }
  }
  return byDefaultTitle;
}

function collectFiles(inputs, extensions) {
  const found = [];
  for (const rawInput of inputs) {
    const resolved = manifest.validateSafePath(rawInput, 'input path');
    manifest.rejectLinksAlongPath(resolved);
    const stat = fs.lstatSync(resolved);
    if (stat.isSymbolicLink()) {
      throw new Error(`refusing to traverse symlink input: ${resolved}`);
    }
    if (stat.isFile()) {
      found.push(resolved);
    } else if (stat.isDirectory()) {
      walkDirectory(resolved, extensions, found, 0);
    }
  }
  found.sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  return found;
}

function walkDirectory(dir, extensions, out, depth) {
  if (depth > MAX_WALK_DEPTH) {
    throw new Error(`directory recursion depth exceeds limit ${MAX_WALK_DEPTH}: ${dir}`);
  }
  const entries = fs.readdirSync(dir, { withFileTypes: true });
  entries.sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0));
  for (const entry of entries) {
    if (entry.isSymbolicLink()) {
      continue;
    }
    const full = path.join(dir, entry.name);
    const stat = fs.lstatSync(full);
    if (stat.isSymbolicLink()) {
      continue;
    }
    if (stat.isDirectory()) {
      if (!SKIPPED_DIRS.has(entry.name)) {
        walkDirectory(full, extensions, out, depth + 1);
      }
    } else if (stat.isFile() && matchesTestFileName(entry.name, extensions)) {
      out.push(full);
    }
  }
}

function matchesTestFileName(name, extensions) {
  const lower = name.toLowerCase();
  for (const ext of extensions) {
    const lowExt = ext.toLowerCase();
    if (lower.endsWith(`.test${lowExt}`) || lower.endsWith(`.spec${lowExt}`)
        || lower.endsWith(`_test${lowExt}`) || lower.endsWith(`-test${lowExt}`)
        || ((lower.startsWith('test_') || lower.startsWith('test-')) && lower.endsWith(lowExt))) {
      return true;
    }
  }
  return false;
}

function discoverFiles(fileInputs, options) {
  const opts = options || {};
  // A framework given names every case; otherwise each file says its own (`jest`, `vitest` or `node-test`).
  const framework = opts.framework || null;
  const projectRoot = opts.projectRoot || process.cwd();
  const kinds = opts.kinds || manifest.loadTestKindMap(projectRoot);
  const extensions = opts.extensions || ['.js', '.ts', '.jsx', '.tsx', '.mjs', '.cjs', '.mts', '.cts'];
  const files = collectFiles(fileInputs, extensions);
  const byRef = new Map();

  for (const file of files) {
    const source = new TextDecoder('utf-8', { fatal: true })
      .decode(manifest.readPlainFileSync(file, MAX_METADATA_FILE_BYTES));
    const discovered = discoverInSource(source, file, { framework, kinds, projectRoot });
    for (const item of discovered) {
      const existing = byRef.get(item.testRef);
      if (!existing) {
        if (byRef.size >= manifest.MAX_CASES) {
          throw new Error(`discovered test cases exceed limit ${manifest.MAX_CASES}`);
        }
        byRef.set(item.testRef, item);
      } else {
        if (item.disabled && !existing.disabled) {
          existing.disabled = true;
        }
        if (item.tags && item.tags.length > 0) {
          existing.tags = manifest.normalizeTags([...existing.tags, ...item.tags]);
        }
        fillMissingDetails(existing, item);
      }
    }
  }
  return Array.from(byRef.values());
}

function writeDiscoveredManifest(fileInputs, options) {
  const opts = options || {};
  if (!opts.out) {
    throw new Error('--out=<file> is required');
  }
  const framework = opts.framework || null;
  const defaultTool = framework ? `veridger-${framework}-discover` : 'veridger-js-discover';
  const tool = manifest.sanitizeFreeText(opts.tool, manifest.MAX_TOOL_CHARS) || defaultTool;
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
  let framework = defaultFramework || null;
  let tool = null;
  let toolVersion = manifest.DEFAULT_TOOL_VERSION;
  let filesFrom = null;
  let filesZeroFrom = null;
  const inputs = [];

  for (const arg of argv) {
    if (arg.startsWith('--out=')) {
      out = arg.slice('--out='.length);
    } else if (arg.startsWith('--root=')) {
      const rawRoot = arg.slice('--root='.length);
      projectRoot = manifest.validateSafePath(rawRoot, 'root path');
      manifest.rejectLinksAlongPath(projectRoot);
    } else if (arg.startsWith('--framework=')) {
      framework = arg.slice('--framework='.length);
    } else if (arg.startsWith('--tool=')) {
      tool = arg.slice('--tool='.length);
    } else if (arg.startsWith('--tool-version=')) {
      toolVersion = arg.slice('--tool-version='.length);
    } else if (arg.startsWith('--files-from=')) {
      filesFrom = arg.slice('--files-from='.length);
    } else if (arg.startsWith('--files0-from=')) {
      filesZeroFrom = arg.slice('--files0-from='.length);
    } else if (arg.startsWith('--')) {
      throw new Error(`unknown option: ${arg}`);
    } else {
      inputs.push(arg);
    }
  }

  if (filesFrom) {
    const safeFilesFrom = manifest.validateSafePath(filesFrom, '--files-from path');
    manifest.rejectLinksAlongPath(safeFilesFrom);
    let content;
    try {
      content = new TextDecoder('utf-8', { fatal: true })
        .decode(manifest.readPlainFileSync(safeFilesFrom, MAX_METADATA_FILE_BYTES));
    } catch (refused) {
      throw new Error(`invalid --files-from path: ${filesFrom} (${refused.message})`, { cause: refused });
    }
    for (const line of content.split(/\r?\n/)) {
      const trimmed = line.trim();
      if (trimmed.length > 0) {
        inputs.push(trimmed);
      }
    }
  }

  if (filesZeroFrom) {
    inputs.push(...readNulSeparatedList(filesZeroFrom));
  }

  if (inputs.length === 0) {
    throw new Error('at least one test file or directory is required');
  }
  return writeDiscoveredManifest(inputs, {
    out,
    projectRoot,
    framework,
    tool,
    toolVersion
  });
}

/**
 * The paths of a list that a program writes: UTF-8, each path ended by a NUL byte and taken exactly as written, so a name
 * with a line break or a space at either end arrives as it is. An empty entry is skipped; bytes that are not UTF-8 are refused.
 */
function readNulSeparatedList(listPath) {
  const safeList = manifest.validateSafePath(listPath, '--files0-from path');
  manifest.rejectLinksAlongPath(safeList);
  let content;
  try {
    content = new TextDecoder('utf-8', { fatal: true })
      .decode(manifest.readPlainFileSync(safeList, MAX_METADATA_FILE_BYTES));
  } catch (refused) {
    throw new Error(`invalid --files0-from path: ${listPath} (${refused.message})`, { cause: refused });
  }
  return content.split('\0').filter((entry) => entry.length > 0);
}

if (require.main === module) {
  try {
    process.stdout.write(`${runCli(process.argv.slice(2), null)}\n`);
  } catch (err) {
    process.stderr.write(`veridger-js-discover: ${err.message}\n`);
    process.exit(2);
  }
}

module.exports = {
  discoverFiles,
  loadFileCaseMetadata,
  runCli
};
