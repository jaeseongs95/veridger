// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const fs = require('node:fs');
const path = require('node:path');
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
const MAX_NESTING_DEPTH = 64;
const MAX_METADATA_FILE_BYTES = 2 * 1024 * 1024;

/** Gives the case the details that another declaration of the same test reference has and it lacks. */
function fillMissingDetails(existing, item) {
  for (const field of ['preconditions', 'steps', 'expectedResult', 'priority']) {
    if (!existing[field] && item[field]) existing[field] = item[field];
  }
}

/** An identifier or a private name (`#x`), with the letters of every script and Unicode escapes. */
const IDENTIFIER_RE = /#?(?:[$_\p{ID_Start}]|\\u(?:[0-9a-fA-F]{4}|\{[0-9a-fA-F]+\}))(?:[$\u200C\u200D\p{ID_Continue}]|\\u(?:[0-9a-fA-F]{4}|\{[0-9a-fA-F]+\}))*/uy;
const NUMBER_RE = /[0-9][0-9A-Za-z_.]*/y;
const REGEX_FLAGS_RE = /[0-9A-Za-z_$]*/y;
const BRACED_HEX_RE = /\{[0-9a-fA-F]+}/y;
/** What follows a `?` that marks something optional (TypeScript) and not a condition. */
const OPTIONAL_MARK_RE = /\?\s*[:),;=\]}]/y;

/** The text that the sticky expression matches at `index`, or null. */
function matchAt(regex, text, index) {
  regex.lastIndex = index;
  const found = regex.exec(text);
  return found === null ? null : found[0];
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

/**
 * How many characters may be read in vain for the end of an element that has none; type parameters look like one until then.
 * Past it every '<' is an operator, so no file takes long.
 */
const MAX_CHARS_READ_IN_VAIN = 4 * 1024 * 1024;
/** What stands in a tag only in quotes, in braces, in a comment or in type arguments. */
const NOT_IN_TAG_RE = /[;,()[\]}`!?+*&|%^~@#]/;
/** A '<' and what may follow it in JSX: a name or, for a fragment, the '>'. */
const JSX_START_RE = /<\s*(?:>|[$_\p{ID_Start}])/uy;
/** Type parameters where JSX is allowed too: TypeScript tells them by the ',', the '=' or the `extends` after the name. */
const TYPE_PARAMETERS_RE = /<\s*(?:const\s+)?[$_\p{ID_Start}][$\p{ID_Continue}]*\s*(?:,|=|extends\s+[^\s=>/])/uy;

function tokenize(source, docsBeforeToken, filePath) {
  const tokens = [];
  const text = source && source.charCodeAt(0) === 0xFEFF ? source.slice(1) : (source || '');
  const hashbang = text.startsWith('#!') ? text.search(/[\r\n\u2028\u2029]|$/) : 0;
  // in a .ts file a '<' before an expression is a type assertion; TypeScript allows JSX in .tsx files only
  const jsx = { allowed: !/\.[cm]?ts$/i.test(filePath), unclosed: new Set(), charsLeft: MAX_CHARS_READ_IN_VAIN };
  const nesting = { depth: 0, jsx };
  lex(text, hashbang, tokens, docsBeforeToken, false, nesting);
  return tokens;
}

/** The nesting inside a template interpolation or an element of JSX in `nesting`. */
function nestedIn(nesting) {
  if (nesting.depth >= MAX_NESTING_DEPTH) {
    throw new Error(`template literals and JSX expressions are nested deeper than ${MAX_NESTING_DEPTH}`);
  }
  return { ...nesting, depth: nesting.depth + 1 };
}

const CONTROL_KEYWORDS = new Set(['if', 'while', 'for', 'with']);
/** Keywords that an expression follows. */
const OPERATOR_KEYWORDS = new Set([
  'return', 'throw', 'case', 'default', 'in', 'typeof', 'void', 'delete', 'await', 'yield', 'new', 'instanceof', 'extends'
]);
/** Keywords that a statement follows. */
const STATEMENT_KEYWORDS = new Set(['else', 'do']);
/** Keywords that a pattern or a list of names in braces may follow. */
const BINDING_KEYWORDS = new Set(['const', 'let', 'var', 'import']);
const CLOSER_OF = Object.freeze({ '(': ')', '[': ']', '{': '}' });
const OPENER_OF = Object.freeze({ ')': '(', ']': '[', '}': '{' });

/** What a pair of brackets holds. */
const FrameKind = Object.freeze({ BLOCK: 'block', OBJECT: 'object', CLASS: 'class', GROUP: 'group' });

function isPunctuator(token, value) {
  return token !== undefined && token.type === 'punctuator' && token.value === value;
}

function isKeyword(token, value) {
  return token !== undefined && token.type === 'ident' && !token.property && token.value === value;
}

/**
 * Adds tokens to a list and tells what the grammar of JavaScript says at its end, which one character of the text does not:
 * whether a '/' divides or starts a regular expression, and whether a '{' opens a block or an object. For that every token
 * carries, from the moment it is added,
 *  - `operand`: a value has just ended (a '/' divides it),
 *  - `opensStatement`: a statement may start after it,
 *  - `atStatementStart`: it is the first token of a statement (a name there with a ':' is a label),
 *  - `property`: a name after a '.' or the name of a member of an object or a class, which is never a keyword,
 *  - `close`: on an opening bracket, the index of the bracket that closes it.
 */
class TokenContext {
  constructor(tokens, startsWithExpression) {
    this.tokens = tokens;
    this.startsWithExpression = startsWithExpression;
    this.frames = [TokenContext.newFrame(null, FrameKind.BLOCK, true)];
    this.openBrackets = { '(': 0, '[': 0, '{': 0 };
  }

  /** `endsStatement`: the closing brace ends a statement, so nothing is left there for a '/' to divide. */
  static newFrame(opener, kind, endsStatement) {
    return { opener, kind, endsStatement, control: false, forHead: false, conditions: 0, caseOpen: false, declaration: null };
  }

  get frame() {
    return this.frames[this.frames.length - 1];
  }

  get last() {
    return this.tokens[this.tokens.length - 1];
  }

  isInside(opener) {
    return this.openBrackets[opener] > 0;
  }

  /** Whether a statement may start at the next token; a line break after a value or a `return` ends the one before it. */
  statementStarts(newline) {
    const prev = this.last;
    if (prev === undefined) {
      return !this.startsWithExpression;
    }
    return prev.opensStatement || (newline && (prev.operand || isKeyword(prev, 'return')));
  }

  expressionExpected(newline) {
    const prev = this.last;
    return (prev === undefined || !prev.operand) && !this.statementStarts(newline);
  }

  valueMayStart() {
    const prev = this.last;
    return prev === undefined || !prev.operand;
  }

  add(type, value, flags, spacing) {
    const token = {
      type, value, operand: true, opensStatement: false, property: false, glued: spacing.glued,
      atStatementStart: this.statementStarts(spacing.newline), ...flags
    };
    this.tokens.push(token);
    return token;
  }

  addName(name, spacing) {
    const prev = this.last;
    const isMember = this.startsMemberName(spacing.newline);
    if (isMember || name.startsWith('#') || (isPunctuator(prev, '.') && prev.operand)) {
      this.add('ident', name, { property: true, member: isMember }, spacing);
      return;
    }
    const frame = this.frame;
    if (name === 'function' || name === 'class') {
      const beforeAsync = isKeyword(prev, 'async') && !spacing.newline ? prev : null;
      const isExpression = beforeAsync ? beforeAsync.expressionExpected : this.expressionExpected(spacing.newline);
      const isExported = isKeyword(beforeAsync ? this.tokens[this.tokens.length - 2] : prev, 'default');
      frame.declaration = { isClass: name === 'class', isExpression: isExpression && !isExported };
    } else if (name === 'case') {
      frame.caseOpen = true;
    }
    const isForOf = name === 'of' && frame.forHead && prev !== undefined && prev.operand;
    this.add('ident', name, {
      operand: !OPERATOR_KEYWORDS.has(name) && !STATEMENT_KEYWORDS.has(name) && !isForOf,
      opensStatement: STATEMENT_KEYWORDS.has(name),
      expressionExpected: this.expressionExpected(spacing.newline)
    }, spacing);
  }

  /** Whether a name at this place names a member of the object literal or the class body around it. */
  startsMemberName(newline) {
    const { kind, opener } = this.frame;
    if (kind !== FrameKind.OBJECT && kind !== FrameKind.CLASS) {
      return false;
    }
    const startsMember = (token) => token === opener || Boolean(token.member)
      || (kind === FrameKind.OBJECT ? isPunctuator(token, ',') : isPunctuator(token, ';') || isPunctuator(token, '}'));
    const prev = this.last;
    if (startsMember(prev) || (isPunctuator(prev, '*') && startsMember(this.tokens[this.tokens.length - 2]))) {
      return true;
    }
    return kind === FrameKind.CLASS && newline && prev.operand;
  }

  open(bracket, spacing) {
    const frame = bracket === '{' ? this.braceFrame(spacing) : TokenContext.newFrame(null, FrameKind.GROUP, false);
    if (bracket === '(') {
      const prev = this.last;
      frame.forHead = isKeyword(prev, 'for')
        || (isKeyword(prev, 'await') && isKeyword(this.tokens[this.tokens.length - 2], 'for'));
      frame.control = frame.forHead || (prev !== undefined && isKeyword(prev, prev.value) && CONTROL_KEYWORDS.has(prev.value));
    }
    frame.opener = this.add('punctuator', bracket, { operand: false, opensStatement: frame.kind === FrameKind.BLOCK }, spacing);
    frame.bracket = bracket;
    this.frames.push(frame);
    this.openBrackets[bracket]++;
  }

  /** The frame of a '{': an object, or the body of a class, a function or a member, or a plain block. */
  braceFrame(spacing) {
    const outer = this.frame;
    const prev = this.last;
    const inMembers = outer.kind === FrameKind.OBJECT || outer.kind === FrameKind.CLASS;
    if (isPunctuator(prev, '>') && prev.glued && isPunctuator(this.tokens[this.tokens.length - 2], '=')) {
      return TokenContext.newFrame(null, FrameKind.BLOCK, true);
    }
    // a '>' before the body of a class, a function or a member ends the type arguments of its type
    const endsType = isPunctuator(prev, '>') && (outer.declaration !== null || inMembers);
    if (!endsType && this.expressionExpected(spacing.newline)) {
      return TokenContext.newFrame(null, FrameKind.OBJECT, false);
    }
    if (outer.declaration !== null) {
      const { isClass, isExpression } = outer.declaration;
      outer.declaration = null;
      return TokenContext.newFrame(null, isClass ? FrameKind.CLASS : FrameKind.BLOCK, !isExpression);
    }
    if (!inMembers && prev !== undefined && isKeyword(prev, prev.value) && BINDING_KEYWORDS.has(prev.value)) {
      return TokenContext.newFrame(null, FrameKind.OBJECT, false);
    }
    return TokenContext.newFrame(null, FrameKind.BLOCK, true);
  }

  close(bracket, spacing) {
    const opener = OPENER_OF[bracket];
    let closed = null;
    if (this.isInside(opener)) {
      do {
        closed = this.frames.pop();
        this.openBrackets[closed.bracket]--;
      } while (closed.bracket !== opener);
      closed.opener.close = this.tokens.length;
    }
    const endsStatement = bracket === '}' ? closed === null || closed.endsStatement : closed !== null && closed.control;
    this.add('punctuator', bracket, { operand: !endsStatement, opensStatement: endsStatement }, spacing);
  }

  addPunctuator(value, spacing, isOptionalMark) {
    const frame = this.frame;
    const prev = this.last;
    let operand = false;
    let opensStatement = false;
    if (value === ';') {
      frame.declaration = null;
      frame.conditions = 0;
      frame.caseOpen = false;
      opensStatement = true;
    } else if (value === '?') {
      if (!isOptionalMark && !(prev !== undefined && prev.member)) {
        frame.conditions++;
      }
    } else if (value === ':') {
      opensStatement = this.endsLabel();
    } else if (value === '.') {
      // after the three dots of a spread an expression starts; after one dot a property name does
      operand = !(isPunctuator(prev, '.') && spacing.glued && prev.glued && isPunctuator(this.tokens[this.tokens.length - 2], '.'));
    } else if (value === '!') {
      // the '!' of TypeScript after a value leaves it a value
      operand = prev !== undefined && prev.operand && !spacing.newline;
    } else if ((value === '+' || value === '-') && isPunctuator(prev, value) && spacing.glued) {
      // x++ and x--: a postfix operator, on the line of its operand, leaves a value
      operand = Boolean(prev.followsOperand);
    }
    const followsOperand = prev !== undefined && prev.operand && !spacing.newline;
    this.add('punctuator', value, { operand, opensStatement, followsOperand }, spacing);
  }

  /** Whether the ':' at this place ends a label or a `case`, so that a statement follows it, and not a value or a type. */
  endsLabel() {
    const frame = this.frame;
    const prev = this.last;
    if (frame.conditions > 0) {
      frame.conditions--;
      return false;
    }
    if (frame.kind !== FrameKind.BLOCK) {
      return false;
    }
    if (frame.caseOpen) {
      frame.caseOpen = false;
      return true;
    }
    return prev !== undefined && prev.type === 'ident' && !prev.property && prev.atStatementStart;
  }
}

/**
 * Reads tokens from text[start] into tokens until the end, or, with stopAtBrace, until the '}' that closes a template
 * interpolation or an expression in JSX; answers the index after what it read.
 */
function lex(text, start, tokens, docsBeforeToken, stopAtBrace, nesting) {
  const len = text.length;
  const context = new TokenContext(tokens, stopAtBrace);
  let i = start;
  let tokenEnd = -1;
  let newline = false;

  while (i < len) {
    const ch = text[i];
    if (/\s/.test(ch)) {
      newline = newline || /[\r\n\u2028\u2029]/.test(ch);
      i++;
      continue;
    }
    if (ch === '/' && i + 1 < len && text[i + 1] === '/') {
      i += 2;
      while (i < len && !/[\r\n\u2028\u2029]/.test(text[i])) {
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
      newline = newline || /[\r\n\u2028\u2029]/.test(text.slice(start, end));
      if (docsBeforeToken && text.startsWith('/**', start) && !text.startsWith('/**/', start) && end >= start + 5) {
        const cleaned = cleanDocComment(text.slice(start + 3, end - 2));
        if (cleaned !== null) {
          docsBeforeToken.set(tokens.length, cleaned);
        }
      }
      i = end;
      continue;
    }
    const spacing = { newline, glued: tokenEnd === i };
    const count = tokens.length;
    const elementEnd = ch === '<' && context.valueMayStart() ? jsxElementEnd(text, i, nesting) : -1;
    if (elementEnd >= 0) {
      context.add('jsx', '', null, spacing);
      i = elementEnd;
    } else if (ch === '\'' || ch === '"') {
      const parsed = readQuotedString(text, i, ch);
      context.add('string', parsed.value, null, spacing);
      i = parsed.next;
    } else if (ch === '`') {
      const parsed = readTemplateLiteral(text, i, nestedIn(nesting));
      context.add(parsed.dynamic ? 'template' : 'string', parsed.value, null, spacing);
      i = parsed.next;
    } else if (ch >= '0' && ch <= '9') {
      const number = matchAt(NUMBER_RE, text, i);
      context.add('number', number, null, spacing);
      i += number.length;
    } else if (ch === '/' && context.valueMayStart()) {
      i = skipRegexLiteral(text, i);
      context.add('regex', '', null, spacing);
    } else if (Object.hasOwn(CLOSER_OF, ch)) {
      context.open(ch, spacing);
      i++;
    } else if (Object.hasOwn(OPENER_OF, ch)) {
      if (ch === '}' && stopAtBrace && !context.isInside('{')) {
        return i + 1;
      }
      context.close(ch, spacing);
      i++;
    } else if ('.,;:=!&|^~+-*/%<>?'.indexOf(ch) >= 0) {
      context.addPunctuator(ch, spacing, ch === '?' && isOptionalMark(text, i));
      i++;
    } else {
      const name = matchAt(IDENTIFIER_RE, text, i);
      if (name === null) {
        i++;
      } else {
        context.addName(name.includes('\\') ? readQuotedString(`${name}'`, -1, '\'').value : name, spacing);
        i += name.length;
      }
    }
    if (tokens.length > count) {
      tokenEnd = i;
      newline = false;
    }
  }
  return i;
}

/** The index after the element of JSX whose '<' is at text[start], or -1 when none starts there or it never ends. */
function jsxElementEnd(text, start, nesting) {
  const { jsx } = nesting;
  if (!jsx.allowed || jsx.unclosed.has(start) || jsx.charsLeft <= 0
    || matchAt(JSX_START_RE, text, start) === null || matchAt(TYPE_PARAMETERS_RE, text, start) !== null) {
    return -1;
  }
  const end = readJsxElement(text, start, nestedIn(nesting));
  if (end < 0) {
    jsx.unclosed.add(start);
    jsx.charsLeft -= text.length - start;
  }
  return end;
}

/** Reads an element with its children. The text between tags is no code: only what stands in braces there is. */
function readJsxElement(text, start, nesting) {
  let open = 0;
  let i = start;
  while (i < text.length) {
    if (text[i] === '{') {
      i = lex(text, i + 1, [], null, true, nesting);
    } else if (text[i] === '<') {
      const tag = readJsxTag(text, i, nesting);
      if (tag === null) {
        return -1;
      }
      open += tag.opens;
      i = tag.next;
      if (open <= 0) {
        return i;
      }
    } else {
      i++;
    }
  }
  return -1;
}

/**
 * Reads the tag whose '<' is at text[start]; `opens` is 1 for an opening tag, -1 for a closing one and 0 for one that closes
 * itself. Answers null when the text ends in it or holds what no tag can, so that no tag started there.
 */
function readJsxTag(text, start, nesting) {
  const closing = /^<\s*\//.test(text.slice(start, start + 64));
  let i = start + 1;
  let typeArguments = 0;
  let previous = '<';
  while (i < text.length) {
    const c = text[i];
    if (text.startsWith('/*', i)) {
      const end = text.indexOf('*/', i + 2);
      i = end < 0 ? text.length : end + 2;
    } else if (c === '"' || c === '\'') {
      // a value in quotes has no escapes and may go over lines
      const end = text.indexOf(c, i + 1);
      i = end < 0 ? text.length : end + 1;
      previous = c;
    } else if (c === '{') {
      i = lex(text, i + 1, [], null, true, nesting);
      previous = '}';
    } else if (c === '<' && previous === '=') {
      const end = jsxElementEnd(text, i, nesting);
      if (end < 0) {
        return null;
      }
      i = end;
      previous = '>';
    } else if (c === '<') {
      typeArguments++;
      i++;
    } else if (c === '>' && typeArguments > 0) {
      typeArguments--;
      i++;
    } else if (c === '>') {
      return { opens: closing ? -1 : Number(previous !== '/'), next: i + 1 };
    } else if (typeArguments === 0 && NOT_IN_TAG_RE.test(c)) {
      return null;
    } else {
      previous = /\s/.test(c) ? previous : c;
      i++;
    }
  }
  return null;
}

/** Whether the '?' at text[i] belongs to `?.` or `??`, or marks a TypeScript name as optional, and so asks no condition. */
function isOptionalMark(text, i) {
  const next = text[i + 1];
  return next === '?' || (i > 0 && text[i - 1] === '?') || (next === '.' && !/[0-9]/.test(text[i + 2] || ''))
    || matchAt(OPTIONAL_MARK_RE, text, i) !== null;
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
      return i + 1 + matchAt(REGEX_FLAGS_RE, source, i + 1).length;
    }
    i++;
  }
  return i;
}

function isHex(text) {
  return text.length > 0 && /^[0-9a-fA-F]+$/.test(text);
}

/**
 * Reads the value of the escape sequence whose backslash is at source[start - 1], returning it with the index after it.
 * Matches JavaScript escape rules (\n \r \t \b \f \v \0, \xHH, \uHHHH, \u{H...}, line continuations, and any other character as itself).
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
    const braced = matchAt(BRACED_HEX_RE, source, start + 1);
    // any number of leading zeros: the value counts, not the digits
    const codePoint = braced === null ? Number.POSITIVE_INFINITY : parseInt(braced.slice(1, -1), 16);
    if (codePoint <= 0x10FFFF) {
      return { text: String.fromCodePoint(codePoint), next: start + 1 + braced.length };
    }
  } else if (esc === 'u' && start + 5 <= len && isHex(source.slice(start + 1, start + 5))
      && source.slice(start + 1, start + 5).length === 4) {
    return { text: String.fromCharCode(parseInt(source.slice(start + 1, start + 5), 16)), next: start + 5 };
  }
  return { text: esc, next: start + 1 };
}

/** A string literal from its opening quote at source[start]; a line break ends one that is not closed, as nothing else can. */
function readQuotedString(source, start, quote) {
  const len = source.length;
  let i = start + 1;
  let out = '';
  while (i < len) {
    const c = source[i];
    if (c === '\n' || c === '\r') {
      return { value: out, next: i };
    }
    i++;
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
function readTemplateLiteral(source, start, nesting) {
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
      i = lex(source, i + 1, [], null, true, nesting);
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

/** The index after the bracket that closes the one at tokens[index], or the end of the tokens when none does. */
function skipBalanced(tokens, index) {
  const { close } = tokens[index];
  return close === undefined ? tokens.length : close + 1;
}

/** The range [start, end) without the pairs of parentheses around the whole of it, which change nothing at run time. */
function unwrapParentheses(tokens, start, end) {
  let from = start;
  let to = end;
  while (from < to && isPunctuator(tokens[from], '(') && tokens[from].close === to - 1) {
    from++;
    to--;
  }
  return { start: from, end: to };
}

/** The value of the range when it is one string literal, also in parentheses; else null. */
function stringLiteral(tokens, start, end) {
  const range = unwrapParentheses(tokens, start, end);
  return range.end === range.start + 1 && tokens[range.start].type === 'string' ? tokens[range.start].value : null;
}

/** Whether the range is one pair of brackets `opener` and what is in it. */
function isBracketed(tokens, start, end, opener) {
  return start < end && isPunctuator(tokens[start], opener) && tokens[start].close === end - 1;
}

const CONSTANTS = new Map([
  ['true', true], ['false', false], ['null', null], ['undefined', undefined], ['Infinity', Infinity], ['NaN', NaN]
]);
/** The value of an expression that only a run can tell. */
const UNKNOWN_VALUE = Symbol('unknownValue');

/** The value of the literal in the range (an empty object for every object, list and regular expression), or UNKNOWN_VALUE. */
function literalValue(tokens, start, end) {
  let { start: from, end: to } = unwrapParentheses(tokens, start, end);
  let negations = 0;
  while (from < to && isPunctuator(tokens[from], '!')) {
    negations++;
    ({ start: from, end: to } = unwrapParentheses(tokens, from + 1, to));
  }
  let value = UNKNOWN_VALUE;
  if (isBracketed(tokens, from, to, '{') || isBracketed(tokens, from, to, '[')) {
    value = {};
  } else if (to === from + 1) {
    const token = tokens[from];
    if (token.type === 'string' || (token.type === 'template' && token.value.length > 0)) {
      value = token.value;
    } else if (token.type === 'number') {
      value = numberValue(token.value);
    } else if (token.type === 'regex') {
      value = {};
    } else if (token.type === 'ident' && CONSTANTS.has(token.value)) {
      value = CONSTANTS.get(token.value);
    }
  }
  if (value === UNKNOWN_VALUE || negations === 0) {
    return value;
  }
  return negations % 2 === 1 ? !value : Boolean(value);
}

/** The value of a number literal, with its separators and the mark of a big integer. */
function numberValue(literal) {
  return Number(literal.replace(/_/g, '').replace(/n$/, ''));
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

/** The parts of [start, limit) between the commas that are in no brackets of their own; nothing after a last comma. */
function splitAtCommas(tokens, start, limit) {
  const parts = [];
  let from = start;
  for (let k = start; k < limit; k++) {
    if (tokens[k].close !== undefined) {
      k = tokens[k].close;
    } else if (isPunctuator(tokens[k], ',')) {
      parts.push({ start: from, end: k });
      from = k + 1;
    }
  }
  if (from < limit) {
    parts.push({ start: from, end: limit });
  }
  return parts;
}

function splitTopLevelArgs(tokens, openParenIndex, callEndIndex) {
  return splitAtCommas(tokens, openParenIndex + 1, callEndIndex - 1);
}

/**
 * The members of the object literal that opens at tokens[openBraceIndex], each with the range it takes and, when it is written
 * as `name: value`, the range of its value (`valueStart` is -1 for a method, an accessor, a shorthand, a spread or a computed
 * key). `name` is the property name of a member that starts with a name, a string or a number, else null.
 * @returns {{start: number, end: number, name: string | null, valueStart: number}[]}
 */
function objectMembers(tokens, openBraceIndex) {
  return splitAtCommas(tokens, openBraceIndex + 1, skipBalanced(tokens, openBraceIndex) - 1)
    .filter((part) => part.start < part.end)
    .map(({ start, end }) => {
      const first = tokens[start];
      let name = null;
      if (first.type === 'ident' || first.type === 'string') {
        name = first.value;
      } else if (first.type === 'number') {
        name = String(numberValue(first.value));
      }
      const hasValue = name !== null && start + 2 < end && isPunctuator(tokens[start + 1], ':');
      return { start, end, name, valueStart: hasValue ? start + 2 : -1 };
    });
}

/**
 * The metadata of a `veridgerCase` call from its object literal, checked and normalized as the SDK does when the test runs.
 * Only `name: 'text'` members and a list of texts as tags can be read without running the source; every other form is refused
 * and named, since the manifest, the reporters and tests-scan would all lose what it declares.
 */
function parseCaseMetadata(tokens, openBraceIndex) {
  const declared = {};
  for (const member of objectMembers(tokens, openBraceIndex)) {
    const { name, valueStart, end } = member;
    if (name === null) {
      if (isPunctuator(tokens[member.start], '.')) {
        throw new TypeError('veridgerCase: object spread (...) is not supported in static metadata literals');
      }
      if (isPunctuator(tokens[member.start], '[')) {
        throw new TypeError('veridgerCase: computed keys are not supported in static metadata literals');
      }
      throw new TypeError('veridgerCase: a member of the metadata must be a key with a string literal value');
    }
    sdk.validateMetaKeys([name], null);
    if (valueStart < 0) {
      throw new TypeError(`veridgerCase: '${name}' must be written as a key with a string literal value`);
    }
    declared[name] = parseMetadataValue(tokens, name, valueStart, end);
  }
  return sdk.normalizeMeta(declared, null);
}

function parseMetadataValue(tokens, name, start, end) {
  const text = stringLiteral(tokens, start, end);
  if (text !== null) {
    return text;
  }
  if (end === start + 1 && (isKeyword(tokens[start], 'null') || isKeyword(tokens[start], 'undefined'))) {
    return null;
  }
  if (name === 'tags' && isBracketed(tokens, start, end, '[')) {
    return splitAtCommas(tokens, start + 1, end - 1).map((part) => {
      const tag = stringLiteral(tokens, part.start, part.end);
      if (tag === null) {
        throw new TypeError("veridgerCase: 'tags' must list string literals only");
      }
      return tag;
    });
  }
  // a variable, a call or an expression is known only when the test runs, so discovery cannot write it
  throw new TypeError(`veridgerCase: the value of '${name}' must be a string literal`);
}

/**
 * Whether the argument is an object literal as a whole, the options of the runner, that skips the test or suite. node:test
 * marks a test for every value of `skip` and `todo` but false and undefined, so also for 0 and null; the others ask if the
 * value is true. An empty text gives no reason and runs the test, and counts as no mark, here as in the node:test reporter.
 */
function optionsDisable(tokens, start, end, framework) {
  if (!isBracketed(tokens, start, end, '{')) {
    return false;
  }
  const disables = (value) => value !== UNKNOWN_VALUE
    && (framework === 'node-test' ? value !== undefined && value !== false && value !== '' : Boolean(value));
  return objectMembers(tokens, start).some((member) => member.name !== null && member.valueStart >= 0
    && DISABLED_MODIFIERS.has(member.name) && disables(literalValue(tokens, member.valueStart, member.end)));
}

function parseSuiteCall(tokens, openParenIndex, framework) {
  const callEnd = skipBalanced(tokens, openParenIndex);
  const args = splitTopLevelArgs(tokens, openParenIndex, callEnd);
  let optionsDisabled = false;
  for (let idx = 1; idx < args.length; idx++) {
    const arg = unwrapParentheses(tokens, args[idx].start, args[idx].end);
    if (arg.start >= arg.end) {
      continue;
    }
    if (idx === 1 && isPunctuator(tokens[arg.start], '{')) {
      optionsDisabled = optionsDisable(tokens, arg.start, arg.end, framework);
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

function arrowBodyInfo(tokens, param, bodyIdx, end) {
  if (bodyIdx < end && tokens[bodyIdx].type === 'punctuator' && tokens[bodyIdx].value === '{') {
    return { param, bodyOpenBrace: bodyIdx, bodyEnd: skipBalanced(tokens, bodyIdx) };
  }
  return { param, bodyOpenBrace: -1, bodyEnd: -1, expressionStart: bodyIdx < end ? bodyIdx : -1, expressionEnd: end };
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
      const afterParams = skipBalanced(tokens, k);
      for (let m = afterParams; m < end; m++) {
        if (tokens[m].type === 'punctuator' && tokens[m].value === '{') {
          return { param, bodyOpenBrace: m, bodyEnd: skipBalanced(tokens, m) };
        }
      }
    }
    return null;
  }
  // (param, ...) => { ... }
  if (tokens[k].type === 'punctuator' && tokens[k].value === '(') {
    const param = (k + 1 < end && tokens[k + 1].type === 'ident') ? tokens[k + 1].value : null;
    const afterParams = skipBalanced(tokens, k);
    for (let m = afterParams; m + 1 < end; m++) {
      if (tokens[m].type === 'punctuator' && tokens[m].value === '='
          && tokens[m + 1].type === 'punctuator' && tokens[m + 1].value === '>') {
        return arrowBodyInfo(tokens, param, m + 2, end);
      }
    }
    return null;
  }
  // param => { ... }
  if (tokens[k].type === 'ident' && k + 2 < end
      && tokens[k + 1].type === 'punctuator' && tokens[k + 1].value === '='
      && tokens[k + 2].type === 'punctuator' && tokens[k + 2].value === '>') {
    return arrowBodyInfo(tokens, tokens[k].value, k + 3, end);
  }
  return null;
}

/**
 * The index of the '(' of the call `veridgerCase(...)` or `sdk.veridgerCase(...)` that starts the range, or -1 when the range
 * names no `veridgerCase`. One that is named elsewhere in the argument (another function wraps the call, a condition chooses
 * it) is refused: what it declares would be lost without a word.
 */
function findVeridgerCaseCall(tokens, start, end) {
  let k = start;
  while (k + 2 < end && tokens[k].type === 'ident' && tokens[k].value !== 'veridgerCase' && isPunctuator(tokens[k + 1], '.')) {
    k += 2;
  }
  if (tokens[k].type === 'ident' && tokens[k].value === 'veridgerCase') {
    const open = skipTypeArguments(tokens, k + 1, end);
    if (open < end && isPunctuator(tokens[open], '(')) {
      return open;
    }
  }
  for (let m = start; m < end; m++) {
    if (isPunctuator(tokens[m], '{')) {
      // the body of a function or an object has its own tests
      m = skipBalanced(tokens, m) - 1;
    } else if (tokens[m].type === 'ident' && tokens[m].value === 'veridgerCase') {
      throw new TypeError('veridgerCase: the call veridgerCase({ ... }, callback) must be the whole argument of the test');
    }
  }
  return -1;
}

/**
 * Inspects a test(...) argument list for:
 *  1. node:test options object `{ skip: true }` / `{ todo: true }` ONLY when arg 1 begins with `{`
 *  2. veridgerCase({ kind, testRef, title, purpose, preconditions, steps, expectedResult, priority, tags }, callback)
 *  3. callback parameter and body range for node:test nested subtests (`t.test(...)`)
 */
function parseTestCallExtras(tokens, openParenIndex, callEndIndex, framework) {
  let declared = sdk.normalizeMeta({}, null);
  const result = { disabled: false, callbackParam: null, callbackBodyOpenBrace: -1, callbackBodyEnd: -1 };
  const args = splitTopLevelArgs(tokens, openParenIndex, callEndIndex);

  for (let idx = 1; idx < args.length; idx++) {
    const arg = unwrapParentheses(tokens, args[idx].start, args[idx].end);
    if (arg.start >= arg.end) {
      continue;
    }
    if (idx === 1 && isPunctuator(tokens[arg.start], '{')) {
      result.disabled = optionsDisable(tokens, arg.start, arg.end, framework);
      continue;
    }
    const vcOpen = findVeridgerCaseCall(tokens, arg.start, arg.end);
    if (vcOpen >= 0) {
      const vcArgs = splitTopLevelArgs(tokens, vcOpen, skipBalanced(tokens, vcOpen))
        .map((vcArg) => unwrapParentheses(tokens, vcArg.start, vcArg.end));
      if (vcArgs.length === 0 || !isBracketed(tokens, vcArgs[0].start, vcArgs[0].end, '{')) {
        // metadata held in a variable is known only when the test runs: the manifest, the reporters and tests-scan
        // read the source, so they would all lose it without a word
        throw new TypeError('veridgerCase: the metadata must be an object literal written in the call');
      }
      declared = parseCaseMetadata(tokens, vcArgs[0].start);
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
  return { ...declared, ...result };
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
          j = skipBalanced(tokens, j);
        } else if (mod === 'each' && j < endIdx && (tokens[j].type === 'string' || tokens[j].type === 'template')) {
          j++;
        }
      }

      if (j < endIdx && tokens[j].type === 'punctuator' && tokens[j].value === '(') {
        const [titleArg] = splitTopLevelArgs(tokens, j, skipBalanced(tokens, j));
        const titleTok = titleArg && tokens[unwrapParentheses(tokens, titleArg.start, titleArg.end).start];
        if (titleTok && titleTok.type === 'string' && titleTok.value.trim().length > 0) {
          const title = titleTok.value.trim();
          const inheritedDisabled = disabled || suiteStack.some((s) => s.disabled);
          if (isSuite) {
            const suiteInfo = parseSuiteCall(tokens, j, ctx.framework);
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
              i = skipBalanced(tokens, j);
              continue;
            }
          } else {
            const callEnd = skipBalanced(tokens, j);
            const extra = parseTestCallExtras(tokens, j, callEnd, ctx.framework);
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
            const finalTestRef = extra.testRef || defaultRef;
            const finalCaseKind = ctx.kinds.resolve(extra.kind, ctx.relPath);
            const finalTitle = extra.title || title;
            const finalPurpose = extra.purpose || pendingDoc || finalTitle;
            const finalTags = manifest.normalizeTags(combinedTags);
            const entry = {
              caseKind: finalCaseKind,
              testRef: finalTestRef,
              title: finalTitle,
              purpose: finalPurpose,
              preconditions: extra.preconditions,
              steps: extra.steps,
              expectedResult: extra.expectedResult,
              priority: extra.priority,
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
              entry._customKind = extra.kind;
              entry._customTestRef = extra.testRef;
              entry._customTitle = extra.title;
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
 * Returns a matcher for a `.each`/`.for` title where test(name) is true when name matches the title with any text for each placeholder.
 * It finds the fixed texts in order, each at its first position after the previous one, which suffices for wildcard placeholders.
 * Matching therefore runs in linear time for each fixed text, without backtracking.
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
  return templateSegments(template).join('').replace(/\s+/g, '').length;
}

function discoverInSource(source, filePath, options) {
  const opts = options || {};
  const projectRoot = opts.projectRoot || process.cwd();
  const relPath = manifest.sanitizePath(filePath, projectRoot);
  const docsBeforeToken = new Map();
  const tokens = tokenize(source, docsBeforeToken, filePath);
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
 * A relative name is one below the project root. Returns an empty Map only when no file is there (a runner may name a
 * synthetic path); a path that is unsafe as it is given, a relative one that leaves the project root, one reached through a
 * link, not a plain file, too large, unreadable or with invalid metadata throws, so a reporter never writes cases that
 * silently lost what their source declares.
 */
function loadFileCaseMetadata(filePath, options) {
  const empty = new Map();
  if (typeof filePath !== 'string' || filePath.trim().length === 0) {
    return empty;
  }
  const opts = options || {};
  const projectRoot = opts.projectRoot || process.cwd();
  const resolved = manifest.validateSafePath(filePath, 'source file path', projectRoot);
  if (!path.isAbsolute(filePath) && !manifest.isInsideFolder(path.resolve(projectRoot), resolved)) {
    throw new Error(`the source file path leaves the project root: ${filePath}`);
  }
  manifest.rejectLinksAlongPath(resolved);
  let source;
  try {
    source = new TextDecoder('utf-8', { fatal: true })
      .decode(manifest.readPlainFileSync(resolved, MAX_METADATA_FILE_BYTES));
  } catch (unreadable) {
    if (unreadable && unreadable.code === 'ENOENT') {
      return empty;
    }
    throw manifest.errorCausedBy(unreadable, `cannot read the test metadata of ${resolved}: ${unreadable && unreadable.message}`);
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
      throw manifest.errorCausedBy(refused, `invalid --files-from path: ${filesFrom} (${refused.message})`);
    }
    for (const line of content.split(/\r?\n/)) {
      if (line.trim().length > 0) {
        inputs.push(line);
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
    throw manifest.errorCausedBy(refused, `invalid --files0-from path: ${listPath} (${refused.message})`);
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
