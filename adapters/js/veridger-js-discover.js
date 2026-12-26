// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

const fs = require('node:fs');
const path = require('node:path');
const manifest = require('./veridger-manifest.js');

const SUITE_NAMES = new Set(['describe', 'fdescribe', 'xdescribe', 'suite', 'context']);
const TEST_NAMES = new Set(['it', 'test', 'fit', 'xit', 'xtest']);
const DISABLED_CALLEES = new Set(['xdescribe', 'xit', 'xtest']);
const DISABLED_MODIFIERS = new Set(['skip', 'todo']);
const CHAIN_MODIFIERS = new Set([
  'skip', 'only', 'todo', 'each', 'for', 'concurrent', 'sequential',
  'shuffle', 'fails', 'skipIf', 'runIf', 'extend', 'scoped'
]);
/** The folders of tools and builds; the command line tool skips the same ones (SourceFiles). */
const SKIPPED_DIRS = new Set([
  '.git', 'node_modules', 'build', 'target', 'dist', 'out', 'coverage', '.venv', 'venv', '__pycache__', '.tox', '.pytest_cache', '.gradle',
  '.idea', '.next', '.nuxt', '.mypy_cache'
]);
const MAX_WALK_DEPTH = 64;
const MAX_NESTING_DEPTH = 64;
const MAX_SOURCE_BYTES = 2 * 1024 * 1024;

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

function tokenize(source, filePath) {
  const tokens = [];
  const text = source && source.charCodeAt(0) === 0xFEFF ? source.slice(1) : (source || '');
  const hashbang = text.startsWith('#!') ? text.search(/[\r\n\u2028\u2029]|$/) : 0;
  // in a .ts file a '<' before an expression is a type assertion; TypeScript allows JSX in .tsx files only
  const jsx = { allowed: !/\.[cm]?ts$/i.test(filePath), unclosed: new Set(), charsLeft: MAX_CHARS_READ_IN_VAIN };
  const nesting = { depth: 0, jsx };
  try {
    lex(text, hashbang, tokens, false, nesting);
  } catch (unreadable) {
    throw manifest.errorCausedBy(unreadable, `cannot read the tests of ${filePath}: ${unreadable.message}`);
  }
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
/** Keywords that a line break ends the statement after. */
const JUMP_KEYWORDS = new Set(['return', 'break', 'continue', 'debugger', 'yield']);
/** The ones of them that no expression follows, but a label may. */
const LABEL_KEYWORDS = new Set(['break', 'continue']);
/** Keywords that a statement follows. */
const STATEMENT_KEYWORDS = new Set(['else', 'do']);
/** Keywords that a pattern or a list of names in braces may follow. */
const BINDING_KEYWORDS = new Set(['const', 'let', 'var', 'import']);
/** Words that start a declaration which holds no value, when a name, a text or a list of names follows. */
const DECLARATION_WORDS = new Set(['type', 'interface', 'import', 'declare']);
/** Words that may stand before such a declaration. */
const DECLARATION_PREFIXES = new Set(['export', 'declare', 'default']);
/** Words of TypeScript that a type follows, after a value. */
const ASSERTION_WORDS = new Set(['as', 'satisfies']);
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
 *  - `endsAtNewline`: a line break after it ends its statement, though no value has ended (`return`, `break label`),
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

  /**
   * `endsStatement`: the closing brace ends a statement, so nothing is left there for a '/' to divide. `declares`: the
   * statement read last is a declaration without a value (a type, an import), so a line after it starts a new statement.
   * `asserts`: it holds the type of an `as`, which may go on up to here. `declaring`: what a `let` or `var` has reached, the
   * 'target' (a name with its type, which a new line may end) or its 'value'; null in any other statement.
   */
  static newFrame(opener, kind, endsStatement) {
    return {
      opener, kind, endsStatement, control: false, forHead: false, conditions: 0, caseOpen: false, declaration: null, declares: false,
      asserts: false, declaring: null, isArrowOfType: false
    };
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
    return prev.opensStatement || (newline && (prev.operand || Boolean(prev.endsAtNewline)));
  }

  expressionExpected(newline) {
    const prev = this.last;
    return (prev === undefined || !prev.operand) && !this.statementStarts(newline);
  }

  valueMayStart() {
    const prev = this.last;
    return prev === undefined || !prev.operand;
  }

  /** Whether a '/' at this place starts a regular expression. Throws when a statement and a division read alike. */
  regexMayStart(newline) {
    const { declares, asserts, declaring, kind } = this.frame;
    const prev = this.last;
    const isArrow = isPunctuator(prev, '>') && prev.glued && isPunctuator(this.tokens[this.tokens.length - 2], '=');
    // a '>' or a '}' that ends no value may still end the type
    const mayEndType = this.valueMayStart() ? (isPunctuator(prev, '>') && !isArrow) || isPunctuator(prev, '}')
      : newline && kind === FrameKind.BLOCK;
    if (asserts && mayEndType) {
      throw new Error("a '/' after a type assertion reads as a division and as a regular expression: end the statement with ';' or "
        + 'put the assertion in parentheses');
    }
    return this.valueMayStart() || (newline && (declares || declaring === 'target'));
  }

  /** Keeps `declares` and `asserts` of the frame, before the token is added to it. */
  noteStatement(type, value, { operand = true, property = false }, newline) {
    const { frame, last: prev } = this;
    const isCloser = type === 'punctuator' && Object.hasOwn(OPENER_OF, value);
    if (prev !== undefined && this.statementStarts(newline) && !isCloser && (type !== 'punctuator' || prev.opensStatement)) {
      frame.declares = false;
      frame.asserts = false;
      frame.declaring = null;
    }
    if (!property) {
      this.noteDeclaring(type, value);
    }
    const isName = type === 'ident' && operand;
    if (type === 'ident' && ASSERTION_WORDS.has(value)) {
      frame.asserts = prev !== undefined && (prev.operand || frame.asserts) && !newline;
    } else if (type === 'punctuator' && '+*/%^;'.includes(value)) {
      // the other operators may stand in a type
      frame.asserts = false;
    }
    if (prev === undefined || newline) {
      return;
    }
    const opensNames = type === 'punctuator' && (value === '{' || value === '*') && isKeyword(prev, 'import');
    if ((type === 'string' && isKeyword(prev, 'from')) || (this.isDeclarationWord(prev) && (isName || type === 'string' || opensNames))) {
      frame.declares = true;
    }
  }

  /** Keeps `declaring` of the frame: a comma starts the next name, and the '=' of an arrow in a type starts no value. */
  noteDeclaring(type, value) {
    const { frame, last: prev } = this;
    if (type === 'ident' && (value === 'let' || value === 'var') && !isPunctuator(prev, '.')) {
      frame.declaring = 'target';
    } else if (frame.declaring !== null && type === 'punctuator' && '=,'.includes(value)) {
      frame.isArrowOfType = value === '=' && frame.declaring === 'target';
      frame.declaring = value === '=' ? 'value' : 'target';
    } else if (frame.isArrowOfType && isPunctuator(prev, '=')) {
      frame.declaring = value === '>' ? 'target' : 'value';
      frame.isArrowOfType = false;
    }
  }

  isDeclarationWord(token) {
    if (!isKeyword(token, token.value) || !DECLARATION_WORDS.has(token.value)) {
      return false;
    }
    const before = this.tokens[this.tokens.length - 2];
    return token.atStatementStart || (before !== undefined && before.atStatementStart && isKeyword(before, before.value)
      && DECLARATION_PREFIXES.has(before.value));
  }

  add(type, value, flags, spacing) {
    this.noteStatement(type, value, flags || {}, spacing.newline);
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
    const isLabel = !spacing.newline && prev !== undefined && isKeyword(prev, prev.value) && LABEL_KEYWORDS.has(prev.value);
    const endsAtNewline = isLabel || JUMP_KEYWORDS.has(name);
    this.add('ident', name, {
      operand: !OPERATOR_KEYWORDS.has(name) && !STATEMENT_KEYWORDS.has(name) && !endsAtNewline && !isForOf,
      opensStatement: STATEMENT_KEYWORDS.has(name),
      endsAtNewline,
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
    if (outer.asserts && !spacing.newline && prev.type === 'ident' && ASSERTION_WORDS.has(prev.value)) {
      return TokenContext.newFrame(null, FrameKind.OBJECT, false);
    }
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
 * interpolation or an expression in JSX; answers the index after what it read. Every token has its place in the text, from
 * `start` to before `end`.
 */
function lex(text, start, tokens, stopAtBrace, nesting) {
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
      i = end;
      continue;
    }
    const spacing = { newline, glued: tokenEnd === i };
    const count = tokens.length;
    const tokenStart = i;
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
    } else if (ch === '/' && startsRegex(context, newline, text, i)) {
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
      Object.assign(tokens[count], { start: tokenStart, end: i });
    }
  }
  return i;
}

/** Whether the '/' at text[i] starts a regular expression; the error of one that cannot be told names its line. */
function startsRegex(context, newline, text, i) {
  try {
    return context.regexMayStart(newline);
  } catch (unclear) {
    throw manifest.errorCausedBy(unclear, `line ${lineAt(text, i)}: ${unclear.message}`);
  }
}

/** The number of the line of text[index], from 1. */
function lineAt(text, index) {
  return text.slice(0, index).split(/\r\n|[\n\r\u2028\u2029]/).length;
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
      i = lex(text, i + 1, [], true, nesting);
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
      i = lex(text, i + 1, [], true, nesting);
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
      i = lex(source, i + 1, [], true, nesting);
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

/** The operators before a literal. A number made of an object or a list is not worked out. */
const UNARY_OPERATORS = Object.freeze({
  '!': (value) => !value,
  '+': (value) => (isObject(value) ? UNKNOWN_VALUE : Number(value)),
  '-': (value) => (isObject(value) ? UNKNOWN_VALUE : -Number(value)),
  '~': (value) => (isObject(value) ? UNKNOWN_VALUE : ~Number(value))
});

function isObject(value) {
  return typeof value === 'object' && value !== null;
}

/** The value of the literal in the range (an empty object for every object, list and regular expression), or UNKNOWN_VALUE. */
function literalValue(tokens, start, end) {
  const { start: from, end: to } = withoutAssertion(tokens, start, end);
  if (to > from + 1 && tokens[from].type === 'punctuator' && Object.hasOwn(UNARY_OPERATORS, tokens[from].value)) {
    const operand = literalValue(tokens, from + 1, to);
    return operand === UNKNOWN_VALUE ? operand : UNARY_OPERATORS[tokens[from].value](operand);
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
  return value;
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
 * as `name: value`, the range of its value (`valueStart` is -1 for a method, an accessor, a shorthand or a spread). `name` is the
 * property name of a member that starts with a name, a string, a number or a computed key that is one text, else null;
 * `isComputed` tells of a computed key that only a run can read.
 * @returns {{start: number, end: number, name: string | null, valueStart: number, isComputed: boolean}[]}
 */
function objectMembers(tokens, openBraceIndex) {
  return splitAtCommas(tokens, openBraceIndex + 1, skipBalanced(tokens, openBraceIndex) - 1)
    .filter((part) => part.start < part.end)
    .map(({ start, end }) => {
      const first = tokens[start];
      const isKeyInBrackets = isPunctuator(first, '[');
      const afterKey = isKeyInBrackets ? skipBalanced(tokens, start) : start + 1;
      let name = null;
      if (first.type === 'ident' || first.type === 'string') {
        name = first.value;
      } else if (first.type === 'number') {
        name = String(numberValue(first.value));
      } else if (isKeyInBrackets) {
        name = stringLiteral(tokens, start + 1, afterKey - 1);
      }
      const hasValue = name !== null && afterKey + 1 < end && isPunctuator(tokens[afterKey], ':');
      return { start, end, name, valueStart: hasValue ? afterKey + 1 : -1, isComputed: isKeyInBrackets && name === null };
    });
}

/**
 * The numbers of a `veridgerCase` call from its first argument, checked as the SDK does when the test runs. Only a text or a
 * list of texts can be read without running the source; every other form is refused, since its numbers would be lost.
 */
function literalCaseIds(tokens, start, end) {
  const text = stringLiteral(tokens, start, end);
  if (text !== null) {
    return manifest.checkCaseIds(text);
  }
  if (isBracketed(tokens, start, end, '{')) {
    return manifest.checkCaseIds({});
  }
  if (isBracketed(tokens, start, end, '[')) {
    const ids = splitAtCommas(tokens, start + 1, end - 1).map((part) => stringLiteral(tokens, part.start, part.end));
    if (!ids.includes(null)) {
      return manifest.checkCaseIds(ids);
    }
  }
  throw new TypeError("veridgerCase: the numbers must be written in the call as texts, such as 'SHOP-TC-UNIT-0001', because they "
    + 'are read in the source');
}

/**
 * Whether the argument is an object literal as a whole, the options of the runner, that skips the test or suite. node:test
 * marks a test for every value of `skip` and `todo` but false and undefined, so also for 0 and null; the others ask if the
 * value is true. An empty text gives no reason and runs the test, and counts as no mark, here as in the node:test reporter.
 * Of two members with one name the last one counts, as at run time. Whatever might hide one of the two is refused: a computed key
 * that is no text, a spread, a method or an accessor, `skip` and `todo` without a value, and an object literal that is only a part
 * of the argument.
 */
function optionsDisable(tokens, start, end, ctx) {
  const refuse = (index, why) => ctx.addProblem(`${ctx.placeOf(tokens[index])}: ${why}, because the options are read in the source`);
  if (!isTypeAssertion(tokens, skipBalanced(tokens, start), end)) {
    refuse(start, 'an object literal in the place of the options of a test must be the whole argument');
    return false;
  }
  const disables = (value) => value !== UNKNOWN_VALUE
    && (ctx.framework === 'node-test' ? value !== undefined && value !== false && value !== '' : Boolean(value));
  const members = objectMembers(tokens, start);
  for (const member of members) {
    const isShorthand = member.end === member.start + 1 && tokens[member.start].type === 'ident';
    if (member.isComputed) {
      refuse(member.start, "a computed key in the options of a test must be one text, such as ['skip']");
    } else if (member.valueStart < 0 && (!isShorthand || DISABLED_MODIFIERS.has(member.name))) {
      refuse(member.start, 'the options of a test must be written as names with values, such as { skip: true }');
    }
  }
  const last = new Map(members.filter((member) => member.valueStart >= 0).map((member) => [member.name, member]));
  return Array.from(DISABLED_MODIFIERS, (name) => last.get(name))
    .some((member) => member !== undefined && disables(literalValue(tokens, member.valueStart, member.end)));
}

function parseSuiteCall(tokens, openParenIndex, ctx) {
  const callEnd = skipBalanced(tokens, openParenIndex);
  const args = splitTopLevelArgs(tokens, openParenIndex, callEnd);
  let optionsDisabled = false;
  for (let idx = 1; idx < args.length; idx++) {
    const arg = withoutAssertion(tokens, args[idx].start, args[idx].end);
    if (arg.start >= arg.end) {
      continue;
    }
    if (idx === 1 && isPunctuator(tokens[arg.start], '{')) {
      optionsDisabled = optionsDisable(tokens, arg.start, arg.end, ctx);
      continue;
    }
    const vcOpen = findVeridgerCaseCall(tokens, arg.start, arg.end);
    const [, wrapped] = vcOpen >= 0 ? splitTopLevelArgs(tokens, vcOpen, skipBalanced(tokens, vcOpen)) : [null, arg];
    const cb = wrapped ? extractCallbackInfo(tokens, wrapped.start, wrapped.end) : null;
    if (cb && cb.bodyOpenBrace >= 0) {
      return { bodyOpenBrace: cb.bodyOpenBrace, expressionStart: -1, expressionEnd: -1, optionsDisabled, vcOpen };
    }
    if (cb && cb.expressionStart >= 0) {
      return { bodyOpenBrace: -1, expressionStart: cb.expressionStart, expressionEnd: cb.expressionEnd, optionsDisabled, vcOpen };
    }
  }
  return { bodyOpenBrace: -1, expressionStart: -1, expressionEnd: -1, optionsDisabled, vcOpen: -1 };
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
 * Whether the range is empty or plain type assertions of TypeScript, which change nothing at run time: `as` or `satisfies` and
 * one name, with its type arguments and `[]` after it. Any other type is not told from an operator, so it is none here.
 */
function isTypeAssertion(tokens, start, end) {
  let k = start;
  while (k < end) {
    if (tokens[k].type !== 'ident' || !ASSERTION_WORDS.has(tokens[k].value) || k + 1 >= end || tokens[k + 1].type !== 'ident') {
      return false;
    }
    k = typeArgumentsEnd(tokens, k + 2, end);
    while (k + 1 < end && isPunctuator(tokens[k], '[') && isPunctuator(tokens[k + 1], ']')) {
      k += 2;
    }
  }
  return true;
}

/**
 * The range without the parentheses around the whole of it and the type assertions of TypeScript on it, before a value
 * (`<Options>{ skip: true }`) or after one that is one token or in brackets (`({ skip: true }) as Options`).
 */
function withoutAssertion(tokens, start, end) {
  let range = { start, end };
  for (;;) {
    const { start: from, end: to } = unwrapParentheses(tokens, range.start, range.end);
    if (from >= to) {
      return { start: from, end: to };
    }
    const value = isPunctuator(tokens[from], '<') ? assertedValue(tokens, from, to) : from;
    const valueEnd = tokens[from].close === undefined ? from + 1 : skipBalanced(tokens, from);
    if (value > from) {
      range = { start: value, end: to };
    } else if (valueEnd < to && isTypeAssertion(tokens, valueEnd, to)) {
      range = { start: from, end: valueEnd };
    } else {
      return { start: from, end: to };
    }
  }
}

/** The index after the `<Type>` that starts at tokens[start], where a value starts, so that the '<' compares nothing. */
function assertedValue(tokens, start, end) {
  let depth = 0;
  for (let k = start; k < end; k = tokens[k].close === undefined ? k + 1 : skipBalanced(tokens, k)) {
    if (isPunctuator(tokens[k], '<')) {
      depth++;
    } else if (isPunctuator(tokens[k], '>') && !isPunctuator(tokens[k - 1], '=')) {
      depth--;
      if (depth === 0) {
        return k + 1;
      }
    }
  }
  return start;
}

/**
 * The index of the '(' of the call `veridgerCase(...)` or `sdk.veridgerCase(...)` that the range is as a whole, or -1 when it is
 * anything else, also when more follows the call.
 */
function findVeridgerCaseCall(tokens, start, end) {
  let k = start;
  while (k + 2 < end && tokens[k].type === 'ident' && tokens[k].value !== 'veridgerCase' && isPunctuator(tokens[k + 1], '.')) {
    k += 2;
  }
  if (tokens[k].type === 'ident' && tokens[k].value === 'veridgerCase') {
    const open = skipTypeArguments(tokens, k + 1, end);
    if (open < end && isPunctuator(tokens[open], '(') && isTypeAssertion(tokens, skipBalanced(tokens, open), end)) {
      return open;
    }
  }
  return -1;
}

/**
 * Inspects a test(...) argument list for:
 *  1. node:test options object `{ skip: true }` / `{ todo: true }` ONLY when arg 1 begins with `{`
 *  2. veridgerCase('<number>' | ['<number>', ...], callback)
 *  3. callback parameter and body range for node:test nested subtests (`t.test(...)`)
 * What is wrong with the numbers is added to `problems`. The '(' of the veridgerCase call that it read is added to `readCalls`.
 */
function parseTestCallExtras(tokens, openParenIndex, callEndIndex, ctx, problems) {
  const result = { caseIds: [], disabled: false, callbackParam: null, callbackBodyOpenBrace: -1, callbackBodyEnd: -1 };
  const args = splitTopLevelArgs(tokens, openParenIndex, callEndIndex);

  for (let idx = 1; idx < args.length; idx++) {
    let arg = withoutAssertion(tokens, args[idx].start, args[idx].end);
    if (arg.start >= arg.end) {
      continue;
    }
    if (idx === 1 && isPunctuator(tokens[arg.start], '{')) {
      result.disabled = optionsDisable(tokens, arg.start, arg.end, ctx);
      continue;
    }
    const vcOpen = findVeridgerCaseCall(tokens, arg.start, arg.end);
    if (vcOpen >= 0) {
      ctx.readCalls.add(vcOpen);
      const vcArgs = splitTopLevelArgs(tokens, vcOpen, skipBalanced(tokens, vcOpen))
        .map((vcArg) => unwrapParentheses(tokens, vcArg.start, vcArg.end));
      if (vcArgs.length !== 2) {
        problems.push('veridgerCase takes two arguments, the test case numbers and the callback of the test');
        continue;
      }
      try {
        result.caseIds = literalCaseIds(tokens, vcArgs[0].start, vcArgs[0].end);
      } catch (refused) {
        problems.push(refused.message);
      }
      arg = vcArgs[1];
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

/**
 * The index after the TypeScript type arguments `<...>` that start at tokens[j]; j itself for anything else. The '>' of an arrow
 * '=>' in a type does not close them.
 */
function typeArgumentsEnd(tokens, j, endIdx) {
  if (j >= endIdx || !isPunctuator(tokens[j], '<')) {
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
    } else if (tok.value === '>' && !isPunctuator(tokens[k - 1], '=')) {
      depth--;
      if (depth === 0) {
        return k + 1;
      }
    } else if (tok.value === ';' || tok.value === '{' || tok.value === '}') {
      return j;
    }
  }
  return j;
}

/** The index after the type arguments at tokens[j] when a call '(' follows them (it.each<Row>(...)); j itself for anything else. */
function skipTypeArguments(tokens, j, endIdx) {
  const next = typeArgumentsEnd(tokens, j, endIdx);
  return next < endIdx && isPunctuator(tokens[next], '(') ? next : j;
}

/** Whether the '(' at tokens[open] belongs to an `if`, a loop or another statement, and not to a function or a call. */
function isStatementHead(tokens, open) {
  const before = tokens[open - 1];
  return before !== undefined && before.type === 'ident' && !before.property
    && (CONTROL_KEYWORDS.has(before.value) || before.value === 'switch' || before.value === 'catch' || before.value === 'await');
}

/** Whether the '{' at tokens[brace] opens the body of a function, whose tests take their place where the function is called. */
function isFunctionBody(tokens, brace, openerOf) {
  if (isPunctuator(tokens[brace - 1], '>') && isPunctuator(tokens[brace - 2], '=')) {
    return true;
  }
  for (let k = brace - 1; k >= 0; k--) {
    if (isPunctuator(tokens[k], ')')) {
      // right before the body, or before the type that a function gives back
      const endsParameters = k === brace - 1 || isPunctuator(tokens[k + 1], ':');
      return endsParameters && openerOf.has(k) && !isStatementHead(tokens, openerOf.get(k));
    }
    if ([';', '{', '}', '='].some((mark) => isPunctuator(tokens[k], mark))) {
      return false;
    }
  }
  return false;
}

/**
 * Finds the test calls of a range of tokens. `suiteStack` holds what is around them: a describe, a test with subtests, or the
 * body of a function. A frame without a title that can be read is `floating`: a run gives its tests more titles than the
 * source shows.
 */
function scanTokenRange(tokens, startIdx, endIdx, suiteStack, subtestReceiver, ctx, outTests) {
  let braceDepth = 0;
  let i = startIdx;
  const baseSuiteCount = suiteStack.length;

  while (i < endIdx) {
    const tok = tokens[i];
    if (tok.type === 'punctuator' && tok.value === '{') {
      braceDepth++;
      if (!ctx.suiteBodies.has(i) && isFunctionBody(tokens, i, ctx.openerOf)) {
        suiteStack.push({ title: null, floating: true, disabled: false, each: false, bodyDepth: braceDepth });
      }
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
        ctx.firstTestCall = Math.min(ctx.firstTestCall, i);
        // const shared = () => test(...): the function runs where it is called
        const isArrowBody = i > startIdx && isPunctuator(tokens[i - 1], '>') && isPunctuator(tokens[i - 2], '=');
        const [titleArg] = splitTopLevelArgs(tokens, j, skipBalanced(tokens, j));
        const written = titleArg ? stringLiteral(tokens, titleArg.start, titleArg.end) : null;
        const title = written !== null && written.trim().length > 0 ? written.trim() : null;
        if (title !== null || isSuite) {
          const inheritedDisabled = disabled || suiteStack.some((s) => s.disabled);
          if (isSuite) {
            const suiteInfo = parseSuiteCall(tokens, j, ctx);
            if (suiteInfo.vcOpen >= 0) {
              ctx.readCalls.add(suiteInfo.vcOpen);
              ctx.markedSuites.push({ title, open: suiteInfo.vcOpen, start: j, end: skipBalanced(tokens, j) });
              ctx.addProblem(`${testName(ctx.file, titlesOf(suiteStack, title))}: veridgerCase belongs on a test and not on a `
                + 'describe: write the number on each test');
            }
            const frame = {
              title, floating: title === null || isArrowBody, disabled: inheritedDisabled || suiteInfo.optionsDisabled, each
            };
            if (suiteInfo.bodyOpenBrace >= 0 && suiteInfo.bodyOpenBrace < endIdx) {
              ctx.suiteBodies.add(suiteInfo.bodyOpenBrace);
              suiteStack.push({ ...frame, bodyDepth: braceDepth + 1 });
              i = suiteInfo.bodyOpenBrace;
              continue;
            }
            if (suiteInfo.expressionStart >= 0 && suiteInfo.expressionEnd <= endIdx) {
              // describe('S', () => it('x', ...)): the tests of an expression body belong to the suite as well
              suiteStack.push({ ...frame, bodyDepth: -1 });
              scanTokenRange(tokens, suiteInfo.expressionStart, suiteInfo.expressionEnd, suiteStack, null, ctx, outTests);
              suiteStack.pop();
              i = skipBalanced(tokens, j);
              continue;
            }
          } else {
            const callEnd = skipBalanced(tokens, j);
            const found = [];
            const extra = parseTestCallExtras(tokens, j, callEnd, ctx, found);
            const entry = testEntry(ctx.file, suiteStack, {
              title, each, floating: isArrowBody, caseIds: extra.caseIds, disabled: inheritedDisabled || extra.disabled, open: j
            });
            if (extra.caseIds.length > 0 && entry.each && entry.literal === 0) {
              found.push('the title of a numbered test with rows needs a text beside the placeholders, to know its rows by');
            }
            if (extra.callbackBodyOpenBrace >= 0) {
              ctx.testBodies.push({ start: extra.callbackBodyOpenBrace, end: extra.callbackBodyEnd });
            }

            if (extra.callbackParam && extra.callbackBodyOpenBrace >= 0 && extra.callbackBodyEnd <= callEnd) {
              const subtests = [];
              suiteStack.push({
                title,
                floating: isArrowBody,
                disabled: entry.disabled,
                each,
                bodyDepth: -1
              });
              scanTokenRange(
                tokens,
                extra.callbackBodyOpenBrace + 1,
                extra.callbackBodyEnd - 1,
                suiteStack,
                extra.callbackParam,
                ctx,
                subtests
              );
              suiteStack.pop();
              if (extra.caseIds.length > 0 && subtests.some((subtest) => subtest.caseIds.length > 0)) {
                found.push('a test with a number has a subtest with a number: the subtests are results of the test around them, so '
                  + 'write the numbers on one level');
              }
              // the subtests of a numbered test are its results
              if (subtests.length > 0 && extra.caseIds.length === 0) {
                found.forEach((problem) => ctx.addProblem(`${entry.name}: ${problem}`));
                outTests.push(...subtests);
                i = callEnd;
                continue;
              }
            }

            found.forEach((problem) => ctx.addProblem(`${entry.name}: ${problem}`));
            outTests.push(entry);
            i = callEnd;
            continue;
          }
        }
      }
    }
    i++;
  }
}

/** The titles that can be read around and of a test or a suite. */
function titlesOf(suiteStack, title) {
  return [...suiteStack.map((frame) => frame.title), title].filter((text) => text !== null);
}

/** The name of a test: the path of its file and its titles; a blank title is left out. */
function testName(file, titles) {
  return [file, ...titles].filter((part) => typeof part === 'string' && part.trim().length > 0).join(' > ');
}

/**
 * What the source says of one test. `each`: it runs once per row, or its suite does, under titles made from the written ones.
 * `literal` counts the fixed text of the titles from the first one with rows on: the titles above it are the same for every
 * test of the suite, so they tell no row from an unrelated test. `open` is the index of the '(' of its call.
 */
function testEntry(file, suiteStack, { title, each, floating, caseIds, disabled, open }) {
  const titled = [...suiteStack.filter((frame) => frame.title !== null), { title, each }];
  const firstEach = titled.findIndex((frame) => frame.each);
  const titles = titled.map((frame) => frame.title);
  return {
    name: testName(file, titles),
    titles,
    patterns: titled.map((frame) => (firstEach >= 0 ? templatePattern(frame.title) : exactPattern(frame.title))),
    each: firstEach >= 0,
    literal: firstEach >= 0 ? titles.slice(firstEach).reduce((sum, text) => sum + templateLiteralLength(text), 0) : 0,
    floating: floating || suiteStack.some((frame) => frame.floating),
    caseIds,
    disabled,
    open
  };
}

function exactPattern(title) {
  return { test: (name) => name === title };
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

/** The number of characters of a `.each`/`.for` title that are not placeholders. */
function templateLiteralLength(template) {
  return templateSegments(template).join('').replace(/\s+/g, '').length;
}

/** Whether the titles of a run are the ones of a floating test with more titles between and before them. */
function matchesFloating(entry, titles) {
  let next = titles.length - 1;
  if (next < 0 || !entry.patterns[entry.patterns.length - 1].test(titles[next])) {
    return false;
  }
  for (let k = entry.patterns.length - 2; k >= 0; k--) {
    do {
      next--;
    } while (next >= 0 && !entry.patterns[k].test(titles[next]));
    if (next < 0) {
      return false;
    }
  }
  return true;
}

/** What one source file declares: its kind, its tests and the problems found. */
class SourceTests {
  constructor(file, framework) {
    this.file = file;
    this.framework = framework;
    /** The kind; null when the file declares none, undefined when what it declares is refused. */
    this.kind = null;
    this.tests = [];
    this.problems = [];
    /** The suites with a veridgerCase call, which belongs on tests: `open` is the '(' of it, `start` and `end` the suite's call. */
    this.markedSuites = [];
    /** The index of the token that starts the first call of a test or a suite. */
    this.firstTestCall = Number.POSITIVE_INFINITY;
  }

  addProblem(text, ofKind = false) {
    this.problems.push({ text, ofKind });
  }

  /**
   * The test that a run with these titles belongs to, or null when the source does not show it. A test with exactly these
   * titles comes first, then the one with rows and the most fixed text, then one that a function or a suite with a computed
   * title declares. Placeholders alone name nothing for sure; neither do two tests that fit equally well, which is an error
   * when one of them has a number.
   */
  find(titles) {
    const placed = this.tests.filter((entry) => !entry.floating && entry.titles.length === titles.length);
    const exact = placed.find((entry) => entry.titles.every((title, k) => title === titles[k]));
    if (exact) {
      return exact;
    }
    const rows = placed.filter((entry) => entry.literal > 0 && entry.patterns.every((pattern, k) => pattern.test(titles[k])));
    const weigh = (entry) => entry.titles.length * manifest.MAX_NAME_BYTES + Math.min(entry.literal, manifest.MAX_NAME_BYTES - 1);
    return this._best(rows, (entry) => entry.literal, titles)
      || this._best(this.tests.filter((entry) => entry.floating && (!entry.each || entry.literal > 0)
        && matchesFloating(entry, titles)), weigh, titles);
  }

  _best(entries, weigh, titles) {
    const most = Math.max(...entries.map(weigh));
    const best = entries.filter((entry) => weigh(entry) === most);
    if (best.length > 1 && best.some((entry) => entry.name !== best[0].name)) {
      if (best.some((entry) => entry.caseIds.length > 0)) {
        throw new Error(`${testName(this.file, titles)}: this run may belong to ${best.map((entry) => entry.name).join(' or to ')}: `
          + 'give them titles that tell them apart');
      }
      return null;
    }
    return best.length > 0 ? best[0] : null;
  }
}

/** The names of the SDK that the source must show as they are, since it is read and not run. */
const SDK_NAMES = new Set(['veridgerCase', 'veridgerKind']);
/** The words right before a name that a file declares. */
const DECLARED_BY = new Set(['const', 'let', 'var', 'function']);

/**
 * Reads the uses of the SDK that belong to no test: the kind of the file, and what would be lost without a word. A name of the SDK
 * may stand in the body of a test, in a call that is read, and where the file takes or declares it (see keepsName); every other
 * mention might be a call that nobody reads, so it is refused.
 */
function readSdkUses(tokens, ctx, source) {
  const around = [];
  let kindCalls = 0;
  for (let k = 0; k < tokens.length; k++) {
    const tok = tokens[k];
    if (tok.close !== undefined) {
      around.push(k);
      continue;
    }
    if (around.length > 0 && tokens[around[around.length - 1]].close === k) {
      around.pop();
      continue;
    }
    if (isUnreadNumber(tokens, k, around, ctx) && !isInTestBody(tokens, k, around, ctx)) {
      source.addProblem(`${ctx.placeOf(tok)}: the number ${tok.value} is in a call that is not veridgerCase by its name, so it would be `
        + 'lost: the numbers are read in the source');
    }
    if (!SDK_NAMES.has(tok.value) || !isMention(tokens, k)) {
      continue;
    }
    const isKind = tok.value === 'veridgerKind';
    const open = tok.type === 'ident' && !isKeyword(tokens[k - 1], 'function') ? skipTypeArguments(tokens, k + 1, tokens.length) : -1;
    const isCall = isPunctuator(tokens[open], '(');
    if (isCall && isKind) {
      let head = k;
      while (head >= 2 && isPunctuator(tokens[head - 1], '.') && tokens[head - 2].type === 'ident') {
        head -= 2;
      }
      kindCalls++;
      readKindCall(tokens, { head, open, isInside: around.length > 0, isFirst: kindCalls === 1 }, ctx, source);
    } else if (ctx.readCalls.has(open) || isInTestBody(tokens, k, around, ctx)) {
      // read with its test, or no word about a test
    } else if (isCall) {
      source.addProblem(`${ctx.placeOf(tok)}: a call of veridgerCase must be the whole callback argument of a test, whose title is a text`);
    } else if (!keepsName(tokens, k, around[around.length - 1], ctx)) {
      source.addProblem(`${ctx.placeOf(tok)}: ${tok.value} must keep its name and be called by it, because its calls are read in the `
        + 'source', isKind);
    }
  }
}

/** The functions that give a module: of JavaScript, of Jest and of Vitest. */
const MODULE_LOADERS = new Set(['require', 'import', 'requireActual', 'requireMock', 'importActual', 'importMock']);
const SDK_FILE_RE = /(?:^|[\\/])veridger-sdk(?:\.[cm]?[jt]s)?$/;
/** How the source uses the SDK at one place: by a name that can be read, by a key that only a run can read, or as a whole. */
const SdkUse = Object.freeze({ NAMED: 'named', COMPUTED: 'computed', WHOLE: 'whole' });

/**
 * Refuses every use of the SDK that might hide a call. The value of the module may only be taken by an `import` or a declaration
 * of its own (`const sdk = require(...)`), and only a name written after it may follow; whatever else happens to it is unknown
 * here, so it is told and not passed over. Another module that gives the file veridgerCase or veridgerKind holds more than the
 * SDK, so only its computed keys are refused.
 */
function refuseHiddenUses(tokens, isOrdinary, ctx, source) {
  const refuse = (k, use) => source.addProblem(`${ctx.placeOf(tokens[k])}: ${use === SdkUse.COMPUTED
    ? 'a function of the SDK must be called by its name and not by a computed key, because its calls are read in the source'
    : 'the SDK must be used by the names of its functions, such as sdk.veridgerCase, and not as a whole, because its calls are read '
      + 'in the source'}`);
  const { values, names } = moduleUses(tokens, ctx);
  const giveSdk = new Set(tokens.filter((token, k) => isPunctuator(tokens[k + 1], '.') && tokens[k + 2] !== undefined
    && SDK_NAMES.has(tokens[k + 2].value)).map((token) => token.value));
  for (const { start, end, isPromise } of values) {
    // a promise of the SDK that nobody awaits hands it to a function
    const isHandedOn = isPromise && !(tokens[start].atStatementStart && endsValue(tokens, end));
    const use = isHandedOn ? SdkUse.WHOLE : useOfModule(tokens, start, end, ctx);
    if (use !== SdkUse.NAMED && !isOrdinary(start)) {
      refuse(start, use);
    }
  }
  tokens.forEach((token, k) => {
    const held = token.type === 'ident' ? names.get(token.value) : undefined;
    if (held === undefined || held.places.has(k) || !(held.isSdk || giveSdk.has(token.value)) || !standsForValue(tokens, k)) {
      return;
    }
    const use = useOfModule(tokens, k, k + 1, ctx);
    if ((use === SdkUse.COMPUTED || (use === SdkUse.WHOLE && held.isSdk)) && !isOrdinary(k)) {
      refuse(k, use);
    }
  });
}

/** Whether the name at tokens[k] is a variable, also in the shorthand `{ name }`, and no member of something else. */
function standsForValue(tokens, k) {
  const isShorthand = tokens[k].member && [',', '}'].some((mark) => isPunctuator(tokens[k + 1], mark));
  return !tokens[k].property || Boolean(isShorthand);
}

/**
 * The modules that the file takes: `values` are the calls that give the SDK, each with its range, and `names` the variables that hold a
 * whole module, with the places that declare them. `isSdk`: the text of the path names a file veridger-sdk.
 */
function moduleUses(tokens, ctx) {
  const values = [];
  const names = new Map();
  const hold = (k, isSdk) => {
    const held = names.get(tokens[k].value) || { isSdk: false, places: new Set() };
    held.isSdk = held.isSdk || isSdk;
    held.places.add(k);
    names.set(tokens[k].value, held);
  };
  tokens.forEach((token, k) => {
    if (token.type === 'string' && isKeyword(tokens[k - 1], 'from')) {
      importedNames(tokens, k).forEach((name) => hold(name, SDK_FILE_RE.test(token.value)));
    }
    if (token.type !== 'ident' || !MODULE_LOADERS.has(token.value) || !isPunctuator(tokens[k + 1], '(')) {
      return;
    }
    const end = skipBalanced(tokens, k + 1);
    const isSdk = tokens.slice(k + 2, end - 1).some(({ type, value }) => type === 'string' && SDK_FILE_RE.test(value));
    let start = k;
    while (isPunctuator(tokens[start - 1], '.') && tokens[start - 2].type === 'ident') {
      start -= 2;
    }
    const isAwaited = isKeyword(tokens[start - 1], 'await');
    start = isAwaited ? start - 1 : start;
    const { from, to } = wholeValue(tokens, start, end);
    const target = isAssignment(tokens, from - 1) && endsValue(tokens, to) ? declaredBefore(tokens, from - 1, ctx) : -1;
    if (target >= 0 && tokens[target].type === 'ident') {
      hold(target, isSdk);
    }
    if (isSdk) {
      values.push({ start, end, isPromise: token.value.startsWith('import') && !isAwaited && !isKeyword(tokens[start - 1], 'typeof') });
    }
  });
  return { values, names };
}

/** The places of the names that an `import` binds to the whole module whose path is at tokens[k]: `x`, `* as x`, `default as x`. */
function importedNames(tokens, k) {
  const places = [];
  for (let i = k - 2; i > 0 && !isKeyword(tokens[i], 'export') && !isPunctuator(tokens[i], ';'); i--) {
    const [other, before] = [tokens[i - 2], tokens[i - 1]];
    const isWhole = before.value === 'as' && other !== undefined && (isPunctuator(other, '*') || other.value === 'default');
    const isTypeWord = tokens[i].value === 'type' && i < k - 2;
    if (tokens[i].type === 'ident' && !isTypeWord && (isWhole || isKeyword(before, 'import'))) {
      places.push(i);
    }
    if (isKeyword(before, 'import')) {
      break;
    }
  }
  return places;
}

/** What the source does with the module that is the value of the range. */
function useOfModule(tokens, start, end, ctx) {
  if (isKeyword(tokens[start - 1], 'typeof') && !isPunctuator(tokens[end], '[')) {
    return SdkUse.NAMED;
  }
  const { from, to } = wholeValue(tokens, start, end);
  const isOptional = isPunctuator(tokens[to], '?') && isPunctuator(tokens[to + 1], '.');
  const next = isOptional ? to + 2 : to;
  let member = null;
  let memberEnd = next;
  if (isPunctuator(tokens[next], '[')) {
    memberEnd = skipBalanced(tokens, next);
    member = stringLiteral(tokens, next + 1, memberEnd - 1);
    if (member === null) {
      return SdkUse.COMPUTED;
    }
  } else if (isOptional || isPunctuator(tokens[to], '.')) {
    memberEnd = isOptional ? next + 1 : next + 2;
    member = (tokens[memberEnd - 1] || {}).value;
  }
  if (memberEnd > next) {
    // `default` of the namespace of an ES module is the SDK again
    return member === 'default' ? useOfModule(tokens, from, memberEnd, ctx) : SdkUse.NAMED;
  }
  if (!endsValue(tokens, to)) {
    return SdkUse.WHOLE;
  }
  if (tokens[from].atStatementStart) {
    // a statement of its own, such as import('./x.js'); nobody takes its value
    return SdkUse.NAMED;
  }
  const target = isAssignment(tokens, from - 1) ? declaredBefore(tokens, from - 1, ctx) : -1;
  if (target >= 0 && isPunctuator(tokens[target], '{')) {
    return useInPattern(tokens, target);
  }
  // the variable that takes a module from its loader is known, but a second name for that variable is not followed
  const isLoaderCall = isPunctuator(tokens[end - 1], ')');
  return target >= 0 && isLoaderCall ? SdkUse.NAMED : SdkUse.WHOLE;
}

/** How `const { ... } = sdk` takes the functions: a key must be a name or a text, and the rest of the SDK is the SDK. */
function useInPattern(tokens, open) {
  const members = objectMembers(tokens, open);
  if (members.some((member) => member.isComputed)) {
    return SdkUse.COMPUTED;
  }
  return members.some((member) => member.name === null || member.name === 'default') ? SdkUse.WHOLE : SdkUse.NAMED;
}

/** The range with the type assertion after it and the parentheses around it, which change nothing at run time. */
function wholeValue(tokens, start, end) {
  let from = start;
  let to = end;
  for (;;) {
    if (tokens[to] !== undefined && tokens[to].type === 'ident' && ASSERTION_WORDS.has(tokens[to].value) && !tokens[to].atStatementStart) {
      to = assertionEnd(tokens, to);
    }
    const open = tokens[from - 1];
    const isCall = tokens[from - 2] !== undefined && tokens[from - 2].operand;
    if (!isPunctuator(open, '(') || open.close !== to || isCall) {
      return { from, to };
    }
    from--;
    to++;
    from = isKeyword(tokens[from - 1], 'await') ? from - 1 : from;
  }
}

/** The index after the type of the assertion whose word is at tokens[k]. */
function assertionEnd(tokens, k) {
  let end = k + 1;
  while (end < tokens.length && !(end > k + 1 && tokens[end].atStatementStart)
    && ![')', ']', '}', ',', ';', '='].some((mark) => isPunctuator(tokens[end], mark))) {
    end = tokens[end].close === undefined ? end + 1 : skipBalanced(tokens, end);
  }
  return end;
}

/** Whether nothing more is done with a value that ends before tokens[to]; a bracket on the next line goes on with it. */
function endsValue(tokens, to) {
  const next = tokens[to];
  return next === undefined || isPunctuator(next, ';') || isPunctuator(next, ',')
    || (next.atStatementStart && !isPunctuator(next, '(') && !isPunctuator(next, '['));
}

/** Whether tokens[at] is the '=' of a declaration or an assignment. */
function isAssignment(tokens, at) {
  return isPunctuator(tokens[at], '=') && !['=', '!', '<', '>'].some((mark) => isPunctuator(tokens[at - 1], mark) && tokens[at].glued);
}

/** The index of the name or the pattern that is declared with the '=' at tokens[equals], also with a type; -1 for anything else. */
function declaredBefore(tokens, equals, ctx) {
  for (let k = equals - 1; k > 0; k--) {
    k = ctx.openerOf.has(k) ? ctx.openerOf.get(k) : k;
    const before = tokens[k - 1];
    const isDeclared = before !== undefined && isKeyword(before,
      before.value) && (DECLARED_BY.has(before.value) || before.value === 'import');
    if (isDeclared || isPunctuator(before, ',')) {
      const after = tokens[k].close === undefined ? k + 1 : skipBalanced(tokens, k);
      const isTarget = tokens[k].type === 'ident' || isPunctuator(tokens[k], '{');
      return isTarget && (after === equals || isPunctuator(tokens[after], ':')) ? k : -1;
    }
    if (before === undefined || isPunctuator(before, ';') || tokens[k].atStatementStart) {
      return -1;
    }
  }
  return -1;
}

/**
 * Whether the text at tokens[k] is a test case number that a call in the arguments of a test takes and that call is not
 * veridgerCase by its name: `test('t', other('SHOP-TC-UNIT-0001', () => {}))`. Whatever the call is, nobody reads the number.
 */
function isUnreadNumber(tokens, k, around, ctx) {
  if (tokens[k].type !== 'string' || !manifest.isCaseId(tokens[k].value)) {
    return false;
  }
  const calls = around.filter((open) => isPunctuator(tokens[open], '(') && open > 0 && tokens[open - 1].operand);
  const isNamed = (open) => SDK_NAMES.has((tokens[open - 1] || {}).value) || ctx.readCalls.has(open);
  const last = calls.length - 1;
  return last > 0 && !calls.some(isNamed) && calls.slice(0, last).some((open) => takesCallback(tokens, open)
    && isTestCall(tokens, open, ctx.openerOf));
}

/** Whether the '(' at tokens[open] holds the title and the callback of a test, and not its rows or a condition. */
function takesCallback(tokens, open) {
  return !['each', 'for', 'skipIf', 'runIf', 'extend'].includes((tokens[open - 1] || {}).value);
}

/** Whether tokens[k], whose value is a name of the SDK, stands for it: a name, or a text that is a key (`sdk['name']`). */
function isMention(tokens, k) {
  if (tokens[k].type !== 'string') {
    return tokens[k].type === 'ident';
  }
  let from = k - 1;
  let to = k + 1;
  while (isPunctuator(tokens[from], '(') && tokens[from].close === to) {
    from--;
    to++;
  }
  const startsMember = (token) => isPunctuator(token, '{') || isPunctuator(token, ',');
  if (isPunctuator(tokens[from], '[') && tokens[from].close === to) {
    const before = tokens[from - 1];
    return before !== undefined && (before.operand || (startsMember(before) && isPunctuator(tokens[to + 1], ':')));
  }
  return startsMember(tokens[k - 1]) && (isPunctuator(tokens[k + 1], ':') || (tokens[k + 1] !== undefined && tokens[k + 1].value === 'as'));
}

/** The opening brackets around tokens[k], the outermost first. */
function openAround(tokens, k) {
  return Array.from(tokens.keys()).slice(0, k).filter((open) => tokens[open].close !== undefined && tokens[open].close > k);
}

/** Whether tokens[k] stands in the body of a test, which says nothing of the test, and not in the arguments of a test in there. */
function isInTestBody(tokens, k, around, ctx) {
  const start = Math.max(-1, ...ctx.testBodies.filter((body) => body.start < k && k < body.end).map((body) => body.start));
  if (start < 0) {
    return false;
  }
  for (let level = around.length - 1; around[level] > start; level--) {
    const open = around[level];
    if (isPunctuator(tokens[open], '{') && isFunctionBody(tokens, open, ctx.openerOf)) {
      return true;
    }
    if (isPunctuator(tokens[open], '(') && isTestCall(tokens, open, ctx.openerOf)) {
      return false;
    }
  }
  return true;
}

/** Whether the '(' at tokens[open] calls a test: `test(`, `t.test(`, `test.skip(` or `it.each(rows)(`. */
function isTestCall(tokens, open, openerOf) {
  let k = open - 1;
  while (k > 0 && (openerOf.has(k) || (isPunctuator(tokens[k - 1], '.') && CHAIN_MODIFIERS.has(tokens[k].value)))) {
    k = openerOf.has(k) ? openerOf.get(k) - 1 : k - 2;
  }
  return k >= 0 && tokens[k].type === 'ident' && TEST_NAMES.has(tokens[k].value);
}

/**
 * Whether the name of the SDK at tokens[k], in the brackets that open at tokens[opener], is taken or declared under that name:
 * `import { x }`, `const { x } = ...`, `const x = ...`, `const x = sdk.x`, `function x`, or the key of an object (`{ x: stub() }`).
 */
function keepsName(tokens, k, opener, ctx) {
  const { value: name } = tokens[k];
  const isDeclared = (at) => DECLARED_BY.has((tokens[at - 1] || {}).value) && isKeyword(tokens[at - 1], tokens[at - 1].value);
  if (isDeclared(k)) {
    return true;
  }
  if (isPunctuator(tokens[k - 1], '.')) {
    let head = k;
    while (head >= 2 && isPunctuator(tokens[head - 1], '.')) {
      head = ctx.openerOf.has(head - 2) ? ctx.openerOf.get(head - 2) - 1 : head - 2;
    }
    const next = tokens[k + 1];
    return isPunctuator(tokens[head - 1], '=') && tokens[head - 2].value === name && isDeclared(head - 2)
      && (next === undefined || next.atStatementStart || isPunctuator(next, ';'));
  }
  if (!isPunctuator(tokens[opener], '{')) {
    return false;
  }
  const { close } = tokens[opener];
  const part = splitAtCommas(tokens, opener + 1, close).find(({ start, end }) => start <= k && k < end);
  const isAssigned = (at) => isPunctuator(tokens[at], '=') && !(isPunctuator(tokens[at + 1], '=') || isPunctuator(tokens[at + 1], '>'));
  const isImport = isKeyword(tokens[close + 1], 'from') && !isKeyword(tokens[opener - 1], 'export') && !isKeyword(tokens[opener - 2], 'export');
  if (isImport || isAssigned(close + 1)) {
    const last = tokens[part.end - 1];
    return last.type === 'ident' && last.value === name && !tokens.slice(part.start, part.end).some((token) => isPunctuator(token, '='));
  }
  // `{ x: other }` may be a pattern that gives the name another one
  const isOtherName = tokens[k + 2] !== undefined && tokens[k + 2].type === 'ident' && (k + 3 === part.end || isAssigned(k + 3));
  return k === part.start && isPunctuator(tokens[k + 1], ':') && !isOtherName;
}

function readKindCall(tokens, { head, open, isInside, isFirst }, ctx, source) {
  const refuse = (why) => {
    source.addProblem(`${ctx.file}: ${why}`, true);
    if (isFirst) {
      source.kind = undefined;
    }
  };
  const before = tokens[head - 1];
  const isConditional = isKeyword(before, 'else') || isKeyword(before, 'do')
    || (isPunctuator(before, ')') && ctx.openerOf.has(head - 1) && isStatementHead(tokens, ctx.openerOf.get(head - 1)));
  if (isInside || !tokens[head].atStatementStart || isConditional || head > ctx.firstTestCall) {
    refuse('veridgerKind must be a statement of its own at the top of the file, before its tests; a describe or a test cannot '
      + 'change the kind');
    return;
  }
  if (!isFirst) {
    refuse('veridgerKind is called twice, and the tests of a file have one kind');
    return;
  }
  const args = splitTopLevelArgs(tokens, open, skipBalanced(tokens, open));
  const kind = args.length === 1 ? stringLiteral(tokens, args[0].start, args[0].end) : null;
  if (kind === null) {
    refuse("veridgerKind takes one kind, written in the call as a text, such as veridgerKind('UNIT')");
    return;
  }
  try {
    source.kind = manifest.checkKind(kind);
  } catch (refused) {
    refuse(refused.message);
  }
}

function discoverInSource(source, filePath, options) {
  const opts = options || {};
  const projectRoot = opts.projectRoot || process.cwd();
  const file = manifest.relativePath(filePath, projectRoot);
  const tokens = tokenize(source, filePath);
  const framework = opts.framework || detectFrameworkFromTokens(tokens, 'jest');
  const found = new SourceTests(file, framework);
  const openerOf = new Map();
  tokens.forEach((token, k) => {
    if (token.close !== undefined) {
      openerOf.set(token.close, k);
    }
  });
  const ctx = {
    framework,
    file,
    openerOf,
    addProblem: (text) => found.addProblem(text),
    /** the file and the line of a token */
    placeOf: (token) => `${file}:${lineAt(source, token.start)}`,
    markedSuites: found.markedSuites,
    /** the '(' of the calls of veridgerCase that a test or a describe has read */
    readCalls: new Set(),
    testBodies: [],
    suiteBodies: new Set(),
    firstTestCall: Number.POSITIVE_INFINITY
  };
  scanTokenRange(tokens, 0, tokens.length, [], null, ctx, found.tests);
  found.firstTestCall = ctx.firstTestCall;
  refuseHiddenUses(tokens, (k) => isInTestBody(tokens, k, openAround(tokens, k), ctx), ctx, found);
  readSdkUses(tokens, ctx, found);
  refuseEqualNames(found);
  return found;
}

/** Two tests of one file with one name cannot be told apart in a run, so neither may have a number. */
function refuseEqualNames(source) {
  const byName = new Map();
  for (const entry of source.tests) {
    const other = byName.get(entry.name);
    if (!other) {
      byName.set(entry.name, entry);
    } else if (other.caseIds.length > 0 || entry.caseIds.length > 0) {
      source.addProblem(`${entry.name}: two tests of the file have this name, so a result cannot be given to the one with the `
        + 'number: give them different titles');
    }
  }
}

/** The text of a source file; the error of one that cannot be read names it. */
function readSource(file) {
  try {
    return new TextDecoder('utf-8', { fatal: true }).decode(manifest.readPlainFileSync(file, MAX_SOURCE_BYTES));
  } catch (unreadable) {
    throw manifest.errorCausedBy(unreadable, `cannot read the tests of ${file}: ${unreadable && unreadable.message}`);
  }
}

/**
 * What a single local test source file declares, for a reporter. A relative name is one below the project root. The answer has
 * no tests when no file is there (a runner may name a synthetic path); a path that is unsafe as it is given, a relative one
 * that leaves the project root, one reached through a link, not a plain file, too large or unreadable throws, so a reporter
 * never writes tests that silently lost what their source declares.
 * @param {string} filePath
 * @param {{projectRoot?: string, framework?: string}} [options]
 * @returns {SourceTests}
 */
function loadFileTests(filePath, options) {
  const opts = options || {};
  if (typeof filePath !== 'string' || filePath.length === 0) {
    return new SourceTests(null, opts.framework || null);
  }
  const projectRoot = manifest.validateProjectRoot(opts.projectRoot || process.cwd());
  const resolved = manifest.validateSafePath(filePath, 'source file path', projectRoot);
  if (!path.isAbsolute(filePath) && !manifest.isInsideFolder(projectRoot, resolved)) {
    throw new Error(`the source file path leaves the project root: ${filePath}`);
  }
  manifest.rejectLinksAlongPath(resolved);
  let source;
  try {
    source = readSource(resolved);
  } catch (unreadable) {
    if (unreadable.cause && unreadable.cause.code === 'ENOENT') {
      return new SourceTests(manifest.relativePath(resolved, projectRoot), opts.framework || null);
    }
    throw unreadable;
  }
  return discoverInSource(source, resolved, { framework: opts.framework, projectRoot });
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

/**
 * The tests of the files, in order, each `{ name, kind, caseIds, framework, path, disabled }`. Throws one error that names
 * every problem of what the files declare.
 */
function discoverFiles(fileInputs, options) {
  const opts = options || {};
  // A framework given names every test; otherwise each file says its own (`jest`, `vitest` or `node-test`).
  const framework = opts.framework || null;
  const projectRoot = manifest.validateProjectRoot(opts.projectRoot || process.cwd());
  const extensions = opts.extensions || ['.js', '.ts', '.jsx', '.tsx', '.mjs', '.cjs', '.mts', '.cts'];
  const collection = new manifest.TestCollection();
  for (const file of collectFiles(fileInputs, extensions)) {
    const source = discoverInSource(readSource(file), file, { framework, projectRoot });
    source.problems.forEach(({ text, ofKind }) => collection.addProblem(text, ofKind));
    for (const { name, caseIds, disabled } of source.tests) {
      collection.add({
        name, kind: source.kind, caseIds, framework: source.framework, path: manifest.sanitizePath(source.file), disabled
      });
    }
  }
  collection.requireNoProblems(true);
  return collection.tests;
}

/** The suite of a manifest: the given one, else the framework, which must then be one for all tests. */
function suiteOf(given, framework, tests) {
  const frameworks = framework ? [framework] : Array.from(new Set(tests.map((test) => test.framework)));
  const suite = manifest.settingName(given, 'suite');
  if (suite === null && frameworks.length > 1) {
    throw new Error(`the tests belong to several frameworks (${frameworks.join(', ')}): name their suite with --suite=<name>`);
  }
  return suite || frameworks[0] || 'jest';
}

function writeDiscoveredManifest(fileInputs, options) {
  const opts = options || {};
  if (!opts.out) {
    throw new Error('--out=<file> is required');
  }
  const framework = manifest.sanitizeFramework(opts.framework);
  const defaultTool = framework ? `veridger-${framework}-discover` : 'veridger-js-discover';
  const tool = manifest.sanitizeFreeText(opts.tool, manifest.MAX_TOOL_CHARS) || defaultTool;
  const toolVersion = opts.toolVersion || manifest.DEFAULT_TOOL_VERSION;
  const tests = discoverFiles(fileInputs, opts);
  const suite = suiteOf(opts.suite, framework, tests);
  const lines = [manifest.formatHeaderLine({ tool, toolVersion, suite }), ...tests.map((test) => manifest.formatTestLine(test))];
  manifest.writeNdjsonAtomically(opts.out, lines);
  return tests.length;
}

function runCli(argv, defaultFramework) {
  let out = null;
  let projectRoot = process.cwd();
  let framework = defaultFramework || null;
  let tool = null;
  let suite = null;
  let toolVersion = manifest.DEFAULT_TOOL_VERSION;
  let filesFrom = null;
  let filesZeroFrom = null;
  const inputs = [];

  for (const arg of argv) {
    if (arg.startsWith('--out=')) {
      out = arg.slice('--out='.length);
    } else if (arg.startsWith('--root=')) {
      projectRoot = manifest.validateProjectRoot(arg.slice('--root='.length));
    } else if (arg.startsWith('--framework=')) {
      framework = arg.slice('--framework='.length);
    } else if (arg.startsWith('--tool=')) {
      tool = arg.slice('--tool='.length);
    } else if (arg.startsWith('--suite=')) {
      suite = arg.slice('--suite='.length);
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
        .decode(manifest.readPlainFileSync(safeFilesFrom, MAX_SOURCE_BYTES));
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
    suite,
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
      .decode(manifest.readPlainFileSync(safeList, MAX_SOURCE_BYTES));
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
  loadFileTests,
  testName,
  runCli,
  // the parser, for veridger-js-migrate.js
  discoverInSource,
  extractCallbackInfo,
  findVeridgerCaseCall,
  isBracketed,
  isKeyword,
  isPunctuator,
  objectMembers,
  readNulSeparatedList,
  readSource,
  skipBalanced,
  splitTopLevelArgs,
  stringLiteral,
  tokenize,
  unwrapParentheses
};
