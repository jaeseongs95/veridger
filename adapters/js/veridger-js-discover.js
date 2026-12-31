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
  'shuffle', 'fails', 'failing', 'skipIf', 'runIf', 'extend', 'scoped'
]);
/** The ones of them that take the rows of a test, and all that take arguments of their own before the title. */
const ROW_MODIFIERS = new Set(['each', 'for']);
const MODIFIERS_WITH_ARGUMENTS = new Set([...ROW_MODIFIERS, 'skipIf', 'runIf', 'extend', 'scoped']);
/** The folders of tools and builds; the command line tool skips the same ones (SourceFiles). */
const SKIPPED_DIRS = new Set([
  '.git', 'node_modules', 'build', 'target', 'dist', 'out', 'coverage', '.venv', 'venv', '__pycache__', '.tox', '.pytest_cache', '.gradle',
  '.idea', '.next', '.nuxt', '.mypy_cache'
]);
const MAX_NESTING_DEPTH = 64;
/** A source or a list of sources is the developer's own file and is read whole: this is no limit that a file can reach. */
const WHOLE_FILE = Number.MAX_SAFE_INTEGER;

/** An identifier or a private name (`#x`), with the letters of every script and Unicode escapes. */
const IDENTIFIER_RE = /#?(?:[$_\p{ID_Start}]|\\u(?:[0-9a-fA-F]{4}|\{[0-9a-fA-F]+\}))(?:[$\u200C\u200D\p{ID_Continue}]|\\u(?:[0-9a-fA-F]{4}|\{[0-9a-fA-F]+\}))*/uy;
/**
 * A number literal: hexadecimal, octal or binary, or decimal with a fraction (also one that starts with its point) and an exponent
 * with its sign, each with separators and the mark of a big integer.
 */
const NUMBER_RE = /0[xX][0-9A-Fa-f_]+n?|0[oO][0-7_]+n?|0[bB][01_]+n?|(?:[0-9][0-9_]*(?:\.[0-9_]*)?|\.[0-9][0-9_]*)(?:[eE][+-]?[0-9][0-9_]*)?n?/y;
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

/** What stands in a tag only in quotes, in braces, in a comment or in type arguments. */
const NOT_IN_TAG_RE = /[;,()[\]}`!?+*&|%^~@#]/;
/** A '<' and what may follow it in JSX: a name or, for a fragment, the '>'. */
const JSX_START_RE = /<\s*(?:>|[$_\p{ID_Start}])/uy;
/** Type parameters where JSX is allowed too: TypeScript tells them by the ',', the '=' or the `extends` after the name. */
const TYPE_PARAMETERS_RE = /<\s*(?:const\s+)?[$_\p{ID_Start}][$\p{ID_Continue}]*\s*(?:,|=|extends\s+[^\s=>/])/uy;

/** What a token is. */
const TokenType = Object.freeze({
  NAME: 'ident',
  PUNCTUATOR: 'punctuator',
  STRING: 'string',
  /** a template with expressions in it, or an element of JSX; what stands in its braces are the tokens up to its END */
  TEMPLATE: 'template',
  JSX: 'jsx',
  END: 'end',
  NUMBER: 'number',
  REGEX: 'regex'
});
/** The two tokens around the expression in braces of a template or of JSX. No source has them, so they are taken for nothing else. */
const EXPRESSION_START = '${';
const EXPRESSION_END = '$}';
/** What the grammar says of a token that is no value and starts no statement (see TokenContext). */
const PLAIN_TOKEN = Object.freeze({
  operand: false, opensStatement: false, property: false, glued: false, startsLine: false, atStatementStart: false
});

/** What the lexer cannot read, at an index of the text. Nothing is guessed after it, since a test could get lost there. */
class UnreadableSource extends Error {
  constructor(message, index) {
    super(message);
    this.index = index;
  }
}

function withoutByteOrderMark(source) {
  return source.charCodeAt(0) === 0xFEFF ? source.slice(1) : source;
}

/** Tells the number of the line, from 1, of an index of the text. */
function lineFinder(text) {
  const starts = [0];
  for (const lineBreak of text.matchAll(/\r\n|[\n\r\u2028\u2029]/g)) {
    starts.push(lineBreak.index + lineBreak[0].length);
  }
  return (index) => {
    let line = 0;
    let after = starts.length;
    while (after - line > 1) {
      const middle = Math.floor((line + after) / 2);
      if (starts[middle] <= index) {
        line = middle;
      } else {
        after = middle;
      }
    }
    return line + 1;
  };
}

/**
 * The tokens of the source, all of them: the expressions in a template or in JSX are code as any other. Throws an error with
 * the file and the line where the source cannot be read.
 */
function tokenize(source, filePath) {
  const text = withoutByteOrderMark(source || '');
  const hashbang = text.startsWith('#!') ? text.search(/[\r\n\u2028\u2029]|$/) : 0;
  // in a .ts file a '<' before an expression is a type assertion; TypeScript allows JSX in .tsx files only
  const jsx = { allowed: !/\.[cm]?ts$/i.test(filePath), unclosed: new Set() };
  const nesting = { tokens: [], depth: 0, jsx };
  try {
    lex(text, hashbang, nesting, false);
  } catch (unreadable) {
    const line = unreadable instanceof UnreadableSource ? `line ${lineFinder(text)(unreadable.index)}: ` : '';
    throw manifest.errorCausedBy(unreadable, `cannot read the tests of ${filePath}: ${line}${unreadable.message}`);
  }
  return nesting.tokens;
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
/** Words of TypeScript in a type that a type follows: before a type, and after one. */
const TYPE_OPERATORS = new Set(['keyof', 'readonly', 'typeof', 'unique', 'infer', 'asserts', 'new', 'abstract']);
const TYPE_JOINERS = new Set(['is', 'extends']);
const CLOSER_OF = Object.freeze({ '(': ')', '[': ']', '{': '}' });
const OPENER_OF = Object.freeze({ ')': '(', ']': '[', '}': '{' });

/** What a pair of brackets holds. */
const FrameKind = Object.freeze({ BLOCK: 'block', OBJECT: 'object', CLASS: 'class', GROUP: 'group' });

function isPunctuator(token, value) {
  return token !== undefined && token.type === TokenType.PUNCTUATOR && token.value === value;
}

function isName(token) {
  return token !== undefined && token.type === TokenType.NAME;
}

function isKeyword(token, value) {
  return isName(token) && !token.property && token.value === value;
}

/** Whether the '=>' of an arrow function or of a function type is at tokens[k]. */
function isArrow(tokens, k) {
  return isPunctuator(tokens[k], '=') && isPunctuator(tokens[k + 1], '>') && tokens[k + 1].glued;
}

/**
 * Adds tokens to a list and tells what the grammar of JavaScript says at its end, which one character of the text does not:
 * whether a '/' divides or starts a regular expression, and whether a '{' opens a block or an object. For that every token
 * carries, from the moment it is added,
 *  - `operand`: a value has just ended (a '/' divides it),
 *  - `opensStatement`: a statement may start after it,
 *  - `endsAtNewline`: a line break after it ends its statement, though no value has ended (`return`, `break label`),
 *  - `startsLine`: a line break stands before it,
 *  - `atStatementStart`: it is the first token of a statement (a name there with a ':' is a label),
 *  - `property`: a name after a '.' or the name of a member of an object or a class, which is never a keyword,
 *  - `close`: on an opening bracket, a template or an element of JSX, the index of the token that closes it,
 *  - `holds` and `isBody`: on an opening bracket, what the pair holds, and whether a '{' opens the body of a function,
 *  - `typeClose` and `typeOpen`: on a '<' and a '>' that may stand around types, the index of the other one,
 *  - `asks` and `answers`: on the '?' and the ':' of a condition.
 */
class TokenContext {
  constructor(tokens, startsWithExpression) {
    this.tokens = tokens;
    /** where the code of this context starts: the tokens before it are around it, and say nothing of its grammar */
    this.first = tokens.length;
    this.startsWithExpression = startsWithExpression;
    this.frames = [TokenContext.newFrame(FrameKind.BLOCK, true)];
  }

  /**
   * `endsStatement`: the closing brace ends a statement, so nothing is left there for a '/' to divide. `declares`: the
   * statement read last is a declaration without a value (a type, an import), so a line after it starts a new statement.
   * `assertsFrom`: where the type of the last `as` in it starts, which may go on up to here; -1 for none. `declaring`: what a `let`
   * or `var` has reached, the 'target' (a name with its type, which a new line may end) or its 'value'; null in any other statement.
   * `givesType`: the ':' after the parameters of a function has come, and its body has not. `angles`: the '<' that may open types.
   */
  static newFrame(kind, endsStatement, isBody = false) {
    return {
      opener: null, bracket: null, kind, endsStatement, isBody, control: false, forHead: false, conditions: 0, caseOpen: false,
      declaration: null, givesType: false, declares: false, assertsFrom: -1, declaring: null, isArrowOfType: false, angles: []
    };
  }

  get frame() {
    return this.frames[this.frames.length - 1];
  }

  /** The token that is `back` places before the next one, or undefined before the start of this code. */
  before(back) {
    const index = this.tokens.length - back;
    return index >= this.first ? this.tokens[index] : undefined;
  }

  get last() {
    return this.before(1);
  }

  /** Whether the last two tokens are the '=>' of an arrow. */
  get endsArrow() {
    return isPunctuator(this.last, '>') && this.last.glued && isPunctuator(this.before(2), '=');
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

  /**
   * Whether the '/' at this place, text[index], starts a regular expression. Throws when a statement and a division read alike.
   */
  regexMayStart(newline, index) {
    const { frame, last: prev } = this;
    // a '>' or a '}' that ends no value may still end the type
    const mayEndType = this.valueMayStart() ? (isPunctuator(prev, '>') && !this.endsArrow) || isPunctuator(prev, '}')
      : newline && frame.kind === FrameKind.BLOCK;
    if (frame.assertsFrom >= 0 && mayEndType && typeEnd(this.tokens, frame.assertsFrom) === this.tokens.length) {
      throw new UnreadableSource("a '/' after a type assertion reads as a division and as a regular expression: end the statement "
        + "with ';' or put the assertion in parentheses", index);
    }
    return this.valueMayStart() || (newline && (frame.declares || frame.declaring === 'target'));
  }

  /** Keeps `declares` and `assertsFrom` of the frame, before the token is added to it. */
  noteStatement(type, value, { operand = true, property = false }, newline) {
    const { frame, last: prev } = this;
    const isPunctuation = type === TokenType.PUNCTUATOR;
    const isCloser = isPunctuation && Object.hasOwn(OPENER_OF, value);
    if (prev !== undefined && this.statementStarts(newline) && !isCloser && (!isPunctuation || prev.opensStatement)) {
      frame.declares = false;
      frame.assertsFrom = -1;
      frame.declaring = null;
      frame.angles = [];
      if (frame.givesType) {
        // a function that is only declared has no body
        frame.declaration = null;
        frame.givesType = false;
      }
    }
    if (!property) {
      this.noteDeclaring(type, value);
    }
    const namesValue = type === TokenType.NAME && operand;
    if (type === TokenType.NAME && !property && ASSERTION_WORDS.has(value)) {
      const isAssertion = prev !== undefined && (prev.operand || frame.assertsFrom >= 0) && !newline;
      frame.assertsFrom = isAssertion ? this.tokens.length + 1 : -1;
    } else if (isPunctuation && '+*/%^;'.includes(value)) {
      // the other operators may stand in a type
      frame.assertsFrom = -1;
    }
    if (prev === undefined || newline) {
      return;
    }
    const opensNames = isPunctuation && (value === '{' || value === '*') && isKeyword(prev, 'import');
    const isText = type === TokenType.STRING;
    if ((isText && isKeyword(prev, 'from')) || (this.isDeclarationWord(prev) && (namesValue || isText || opensNames))) {
      frame.declares = true;
    }
  }

  /** Keeps `declaring` of the frame: a comma starts the next name, and the '=' of an arrow in a type starts no value. */
  noteDeclaring(type, value) {
    const { frame, last: prev } = this;
    if (type === TokenType.NAME && (value === 'let' || value === 'var') && !isPunctuator(prev, '.')) {
      frame.declaring = 'target';
    } else if (frame.declaring !== null && type === TokenType.PUNCTUATOR && '=,'.includes(value)) {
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
    const before = this.before(2);
    return token.atStatementStart || (before !== undefined && before.atStatementStart && isKeyword(before, before.value)
      && DECLARATION_PREFIXES.has(before.value));
  }

  add(type, value, flags, spacing) {
    this.noteStatement(type, value, flags || {}, spacing.newline);
    const token = {
      type, value, operand: true, opensStatement: false, property: false, glued: spacing.glued, startsLine: spacing.newline,
      atStatementStart: this.statementStarts(spacing.newline), ...flags
    };
    this.tokens.push(token);
    return token;
  }

  addName(name, spacing) {
    const prev = this.last;
    const isMember = this.startsMemberName(spacing.newline);
    if (isMember || name.startsWith('#') || (isPunctuator(prev, '.') && prev.operand)) {
      this.add(TokenType.NAME, name, { property: true, member: isMember }, spacing);
      return;
    }
    const frame = this.frame;
    if (name === 'function' || name === 'class') {
      const beforeAsync = isKeyword(prev, 'async') && !spacing.newline ? prev : null;
      const isExpression = beforeAsync ? beforeAsync.expressionExpected : this.expressionExpected(spacing.newline);
      const isExported = isKeyword(beforeAsync ? this.before(2) : prev, 'default');
      frame.declaration = { isClass: name === 'class', isExpression: isExpression && !isExported };
      frame.givesType = false;
    } else if (name === 'case') {
      frame.caseOpen = true;
    }
    const isForOf = name === 'of' && frame.forHead && prev !== undefined && prev.operand;
    const isLabel = !spacing.newline && prev !== undefined && isKeyword(prev, prev.value) && LABEL_KEYWORDS.has(prev.value);
    const endsAtNewline = isLabel || JUMP_KEYWORDS.has(name);
    // the type of a function that gives nothing back, and no operator
    const isVoidType = name === 'void' && frame.givesType && isPunctuator(prev, ':');
    this.add(TokenType.NAME, name, {
      operand: isVoidType || (!OPERATOR_KEYWORDS.has(name) && !STATEMENT_KEYWORDS.has(name) && !endsAtNewline && !isForOf),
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
    if (startsMember(prev) || (isPunctuator(prev, '*') && startsMember(this.before(2)))) {
      return true;
    }
    return kind === FrameKind.CLASS && newline && prev.operand;
  }

  open(bracket, spacing) {
    const frame = bracket === '{' ? this.braceFrame(spacing) : TokenContext.newFrame(FrameKind.GROUP, false);
    if (bracket === '(') {
      const prev = this.last;
      frame.forHead = isKeyword(prev, 'for')
        || (isKeyword(prev, 'await') && isKeyword(this.before(2), 'for'));
      frame.control = frame.forHead || (prev !== undefined && isKeyword(prev, prev.value) && CONTROL_KEYWORDS.has(prev.value));
    }
    frame.opener = this.add(TokenType.PUNCTUATOR, bracket, {
      operand: false, opensStatement: frame.kind === FrameKind.BLOCK, holds: frame.kind, isBody: frame.isBody
    }, spacing);
    frame.bracket = bracket;
    this.frames.push(frame);
  }

  /** The frame of a '{': an object or its type, or the body of a class, a function or a member, or a plain block. */
  braceFrame(spacing) {
    const outer = this.frame;
    const prev = this.last;
    if (outer.assertsFrom === this.tokens.length && !spacing.newline) {
      return TokenContext.newFrame(FrameKind.OBJECT, false);
    }
    if (this.endsArrow) {
      outer.givesType = false;
      return TokenContext.newFrame(FrameKind.BLOCK, true, true);
    }
    const isAfterType = outer.givesType && this.typeMayEnd();
    // a '>' before the body of a class, a function or a member ends the type arguments of its type
    const endsType = isAfterType || (isPunctuator(prev, '>') && (outer.declaration !== null || this.isInMembers));
    if (!endsType && (outer.givesType || this.expressionExpected(spacing.newline))) {
      return TokenContext.newFrame(FrameKind.OBJECT, false);
    }
    outer.givesType = false;
    if (outer.declaration !== null) {
      const { isClass, isExpression } = outer.declaration;
      outer.declaration = null;
      return TokenContext.newFrame(isClass ? FrameKind.CLASS : FrameKind.BLOCK, !isExpression, !isClass);
    }
    if (this.isInMembers) {
      return TokenContext.newFrame(FrameKind.BLOCK, true, isAfterType || isPunctuator(prev, ')'));
    }
    if (prev !== undefined && isKeyword(prev, prev.value) && BINDING_KEYWORDS.has(prev.value)) {
      return TokenContext.newFrame(FrameKind.OBJECT, false);
    }
    return TokenContext.newFrame(FrameKind.BLOCK, true);
  }

  /** Whether the next token stands right in an object or in the body of a class. */
  get isInMembers() {
    return this.frame.kind === FrameKind.OBJECT || this.frame.kind === FrameKind.CLASS;
  }

  /** Whether the type that a function gives back may end with the last token: then a '{' opens the body, else it is of the type. */
  typeMayEnd() {
    const prev = this.last;
    if (prev.type === TokenType.PUNCTUATOR) {
      return ')]}'.includes(prev.value) || (prev.value === '>' && !this.endsArrow);
    }
    return !(isName(prev) && (TYPE_OPERATORS.has(prev.value) || TYPE_JOINERS.has(prev.value)));
  }

  /** Adds the closing bracket at text[index]. A bracket that closes nothing tells that the source was not read as it is meant. */
  close(bracket, spacing, index) {
    const closed = this.frame;
    if (closed.bracket !== OPENER_OF[bracket]) {
      throw new UnreadableSource(`the '${bracket}' closes no bracket that is open`, index);
    }
    this.frames.pop();
    closed.opener.close = this.tokens.length;
    const endsStatement = bracket === '}' ? closed.endsStatement : closed.control;
    this.add(TokenType.PUNCTUATOR, bracket, { operand: !endsStatement, opensStatement: endsStatement }, spacing);
  }

  addPunctuator(value, spacing, isOptionalMark) {
    const frame = this.frame;
    const prev = this.last;
    let operand = false;
    let opensStatement = false;
    let asks = false;
    let answers = false;
    if (value === ';') {
      frame.declaration = null;
      frame.givesType = false;
      frame.conditions = 0;
      frame.caseOpen = false;
      opensStatement = true;
    } else if (value === '?') {
      asks = !isOptionalMark && !(prev !== undefined && prev.member);
      frame.conditions += Number(asks);
    } else if (value === ':') {
      answers = frame.conditions > 0;
      const isOfFunction = this.isInMembers || (frame.declaration !== null && !frame.declaration.isClass);
      frame.givesType = frame.givesType || (!answers && isOfFunction && isPunctuator(prev, ')'));
      opensStatement = this.endsLabel();
    } else if (value === ',') {
      // a comma between type arguments goes on with the type
      frame.givesType = frame.givesType && frame.angles.length > 0;
    } else if (value === '.') {
      // after the three dots of a spread an expression starts; after one dot a property name does
      operand = !(isPunctuator(prev, '.') && spacing.glued && prev.glued && isPunctuator(this.before(2), '.'));
    } else if (value === '!') {
      // the '!' of TypeScript after a value leaves it a value
      operand = prev !== undefined && prev.operand && !spacing.newline;
    } else if ((value === '+' || value === '-') && isPunctuator(prev, value) && spacing.glued) {
      // x++ and x--: a postfix operator, on the line of its operand, leaves a value
      operand = Boolean(prev.followsOperand);
    }
    const followsOperand = prev !== undefined && prev.operand && !spacing.newline;
    const typeOpen = this.noteAngle(value, spacing);
    this.add(TokenType.PUNCTUATOR, value, { operand, opensStatement, followsOperand, asks, answers, typeOpen }, spacing);
  }

  /** Pairs a '>' with the '<' before it, whose types it may close; answers the index of that '<', or undefined for any other sign. */
  noteAngle(value, spacing) {
    const { frame, last: prev } = this;
    if (value === '<') {
      frame.angles.push(this.tokens.length);
    } else if (value === ';' || ((value === '&' || value === '|') && isPunctuator(prev, value) && spacing.glued)) {
      frame.angles = [];
    } else if (value === '>' && !(isPunctuator(prev, '=') && spacing.glued)) {
      const open = frame.angles.pop();
      if (open !== undefined) {
        this.tokens[open].typeClose = this.tokens.length;
      }
      return open;
    }
    return undefined;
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
    return isName(prev) && !prev.property && prev.atStatementStart;
  }
}

/**
 * Reads tokens from text[start] into the tokens of `nesting` until the end, or, with `isNested`, until the '}' that closes a
 * template interpolation or an expression in JSX; answers the index after what it read. Every token has its place in the text,
 * from `start` to before `end`.
 */
function lex(text, start, nesting, isNested) {
  const { tokens } = nesting;
  const len = text.length;
  const context = new TokenContext(tokens, isNested);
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
    if (text.startsWith('//', i)) {
      i += 2;
      while (i < len && !/[\r\n\u2028\u2029]/.test(text[i])) {
        i++;
      }
      continue;
    }
    if (text.startsWith('/*', i)) {
      const close = text.indexOf('*/', i + 2);
      if (close < 0) {
        throw new UnreadableSource('a comment is never closed', i);
      }
      newline = newline || /[\r\n\u2028\u2029]/.test(text.slice(i, close));
      i = close + 2;
      continue;
    }
    const spacing = { newline, glued: tokenEnd === i };
    const count = tokens.length;
    const tokenStart = i;
    const elementEnd = ch === '<' && context.valueMayStart() ? addElement(text, i, context, spacing, nesting) : -1;
    if (elementEnd >= 0) {
      i = elementEnd;
    } else if (ch === '\'' || ch === '"') {
      const parsed = readQuotedString(text, i, ch);
      context.add(TokenType.STRING, parsed.value, null, spacing);
      i = parsed.next;
    } else if (ch === '`') {
      i = addTemplate(text, i, context, spacing, nesting);
    } else if ((ch >= '0' && ch <= '9') || (ch === '.' && text[i + 1] >= '0' && text[i + 1] <= '9')) {
      const number = matchAt(NUMBER_RE, text, i);
      context.add(TokenType.NUMBER, number, null, spacing);
      i += number.length;
    } else if (ch === '/' && context.regexMayStart(newline, i)) {
      i = skipRegexLiteral(text, i);
      context.add(TokenType.REGEX, '', null, spacing);
    } else if (Object.hasOwn(CLOSER_OF, ch)) {
      context.open(ch, spacing);
      i++;
    } else if (Object.hasOwn(OPENER_OF, ch)) {
      if (ch === '}' && isNested && context.frames.length === 1) {
        return i + 1;
      }
      context.close(ch, spacing, i);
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
  const { opener } = context.frame;
  if (opener !== null) {
    throw new UnreadableSource(`the '${opener.value}' is never closed`, opener.start);
  }
  if (isNested) {
    throw new UnreadableSource('an expression in braces is never closed', start - 1);
  }
  return i;
}

/** Reads the expression in the braces of a template or of JSX, from text[start] on, with a token before and one after it. */
function readExpression(text, start, nesting) {
  const { tokens } = nesting;
  const open = { ...PLAIN_TOKEN, type: TokenType.PUNCTUATOR, value: EXPRESSION_START, start: start - 1, end: start };
  tokens.push(open);
  const next = lex(text, start, nesting, true);
  open.close = tokens.length;
  tokens.push({ ...PLAIN_TOKEN, type: TokenType.PUNCTUATOR, value: EXPRESSION_END, start: next - 1, end: next });
  return next;
}

/** Ends the template or the element that `holder` started; `next` is the index of the text after it. It is a value as a whole. */
function closeHolder(tokens, holder, next) {
  holder.close = tokens.length;
  tokens.push({ ...PLAIN_TOKEN, type: TokenType.END, value: '', operand: true, start: next - 1, end: next });
}

/** Adds the template literal at text[start]: a text when it has no expressions. Answers the index after it. */
function addTemplate(text, start, context, spacing, nesting) {
  const { tokens } = nesting;
  const template = context.add(TokenType.TEMPLATE, '', null, spacing);
  const count = tokens.length;
  const { value, next } = readTemplateLiteral(text, start, nestedIn(nesting));
  template.value = value;
  if (tokens.length === count) {
    template.type = TokenType.STRING;
  } else {
    closeHolder(tokens, template, next);
  }
  return next;
}

/** Adds the element of JSX at text[start]; answers the index after it, or -1 when none is there, and then nothing has changed. */
function addElement(text, start, context, spacing, nesting) {
  const { tokens } = nesting;
  const { frame } = context;
  const count = tokens.length;
  const before = { ...frame };
  const element = context.add(TokenType.JSX, '', null, spacing);
  const next = jsxElementEnd(text, start, nesting);
  if (next < 0) {
    tokens.length = count;
    Object.assign(frame, before);
  } else if (tokens.length > count + 1) {
    closeHolder(tokens, element, next);
  }
  return next;
}

/** The index after the element of JSX whose '<' is at text[start], or -1 when none starts there or it never ends. */
function jsxElementEnd(text, start, nesting) {
  const { jsx } = nesting;
  if (!jsx.allowed || jsx.unclosed.has(start)
    || matchAt(JSX_START_RE, text, start) === null || matchAt(TYPE_PARAMETERS_RE, text, start) !== null) {
    return -1;
  }
  let end = -1;
  try {
    end = readJsxElement(text, start, nestedIn(nesting));
  } catch (unreadable) {
    // no element, then: what cannot be read here is told when the '<' is read as an operator
    if (!(unreadable instanceof UnreadableSource)) {
      throw unreadable;
    }
  }
  if (end < 0) {
    jsx.unclosed.add(start);
  }
  return end;
}

/**
 * Reads an element with its children. The text between tags is no code: only what stands in braces there is.
 *
 * <p>When it never ends, no element that is still open in it ends either. Each of them is noted as unclosed, so none is read
 * again: a file of elements without an end, such as one of type parameters, is read once and not once for each of them.
 */
function readJsxElement(text, start, nesting) {
  /** Where the elements that are still open start. */
  const open = [];
  let ended = false;
  try {
    let i = start;
    while (i < text.length) {
      if (text[i] === '{') {
        i = readExpression(text, i + 1, nesting);
      } else if (text[i] === '<') {
        const tag = readJsxTag(text, i, nesting);
        if (tag === null) {
          return -1;
        }
        if (tag.opens > 0) {
          open.push(i);
        } else if (tag.opens < 0) {
          open.pop();
        }
        i = tag.next;
        if (open.length === 0) {
          ended = true;
          return i;
        }
      } else {
        i++;
      }
    }
    return -1;
  } finally {
    if (!ended) {
      open.forEach((place) => nesting.jsx.unclosed.add(place));
    }
  }
}

/**
 * Reads the tag whose '<' is at text[start]; `opens` is 1 for an opening tag, -1 for a closing one and 0 for one that closes
 * itself. Answers null when the text ends in it or holds what no tag can, so that no tag started there.
 */
function readJsxTag(text, start, nesting) {
  const closing = /^<\s*\//.test(text.slice(start, start + 64));
  let i = start + 1;
  // the '<' of the type arguments that no '>' has closed: when the tag never ends, no tag starts at any of them
  const typeArguments = [];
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
      i = readExpression(text, i + 1, nesting);
      previous = '}';
    } else if (c === '<' && previous === '=') {
      const end = jsxElementEnd(text, i, nesting);
      if (end < 0) {
        break;
      }
      i = end;
      previous = '>';
    } else if (c === '<') {
      typeArguments.push(i);
      i++;
    } else if (c === '>' && typeArguments.length > 0) {
      typeArguments.pop();
      i++;
    } else if (c === '>') {
      return { opens: closing ? -1 : Number(previous !== '/'), next: i + 1 };
    } else if (typeArguments.length === 0 && NOT_IN_TAG_RE.test(c)) {
      return null;
    } else {
      previous = /\s/.test(c) ? previous : c;
      i++;
    }
  }
  typeArguments.forEach((place) => nesting.jsx.unclosed.add(place));
  return null;
}

/** Whether the '?' at text[i] belongs to `?.` or `??`, or marks a TypeScript name as optional, and so asks no condition. */
function isOptionalMark(text, i) {
  const next = text[i + 1];
  return next === '?' || (i > 0 && text[i - 1] === '?') || (next === '.' && !/[0-9]/.test(text[i + 2] || ''))
    || matchAt(OPTIONAL_MARK_RE, text, i) !== null;
}

/** The index after the regular expression at source[start], which ends on its line. */
function skipRegexLiteral(source, start) {
  const len = source.length;
  let i = start + 1;
  let inClass = false;
  while (i < len && !/[\n\r\u2028\u2029]/.test(source[i])) {
    const c = source[i];
    if (c === '\\') {
      i += 2;
      continue;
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
  throw new UnreadableSource('a regular expression is never closed', start);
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
  if (Object.hasOwn(simple, esc)) {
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

/** A string literal from its opening quote at source[start], which ends on its line. */
function readQuotedString(source, start, quote) {
  const len = source.length;
  let i = start + 1;
  let out = '';
  while (i < len && source[i] !== '\n' && source[i] !== '\r') {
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
  throw new UnreadableSource('a text is never closed', start);
}

/**
 * A template literal from its opening backtick at source[start]: its cooked text without the expressions in it, with the index
 * after it. An expression is read with the lexer of the code, so a string, a regular expression or a nested template in it ends
 * where JavaScript ends it, and its tokens are there as any others.
 */
function readTemplateLiteral(source, start, nesting) {
  const len = source.length;
  let i = start + 1;
  let out = '';
  while (i < len) {
    const c = source[i++];
    if (c === '`') {
      return { value: out, next: i };
    }
    if (c === '\\' && i < len) {
      const escape = readEscape(source, i);
      out += escape.text;
      i = escape.next;
      continue;
    }
    if (c === '$' && i < len && source[i] === '{') {
      i = readExpression(source, i + 1, nesting);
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
  throw new UnreadableSource('a template is never closed', start);
}

/** The index after tokens[index], or, for one that holds others, after the token that closes it. */
function skipBalanced(tokens, index) {
  return (tokens[index].close ?? index) + 1;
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
  return range.end === range.start + 1 && tokens[range.start].type === TokenType.STRING ? tokens[range.start].value : null;
}

/** Whether the range is one pair of brackets `opener` and what is in it. */
function isBracketed(tokens, start, end, opener) {
  return start < end && isPunctuator(tokens[start], opener) && tokens[start].close === end - 1;
}

const CONSTANTS = new Map([
  ['true', true], ['false', false], ['null', null], ['undefined', undefined], ['Infinity', Infinity], ['NaN', NaN]
]);
/** Operators that are words, so that they are no names of values. */
const WORD_OPERATORS = new Set(['typeof', 'void', 'in', 'instanceof', 'function', 'async', 'class', 'new']);
/** The value of an expression that is not worked out here. */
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

/**
 * The value of the expression in the range when it is a literal (an empty object for every object, list, regular expression and
 * function), one with an operator before it, or a sum of such; else UNKNOWN_VALUE.
 */
function literalValue(tokens, start, end) {
  const { start: from, end: to } = withoutAssertion(tokens, start, end);
  if (from >= to) {
    return UNKNOWN_VALUE;
  }
  const summands = splitAt(tokens, from, to, (k) => k > from && isPunctuator(tokens[k], '+') && tokens[k - 1].operand);
  if (summands.length > 1) {
    const values = summands.map((part) => literalValue(tokens, part.start, part.end));
    return values.some((value) => value === UNKNOWN_VALUE || isObject(value)) ? UNKNOWN_VALUE : values.reduce((sum, value) => sum + value);
  }
  const callback = extractCallbackInfo(tokens, from, to);
  if (isBracketed(tokens, from, to, '{') || isBracketed(tokens, from, to, '[') || (callback !== null && callback.end === to)) {
    return {};
  }
  const token = tokens[from];
  if (skipBalanced(tokens, from) !== to) {
    const isOperator = token.type === TokenType.PUNCTUATOR && Object.hasOwn(UNARY_OPERATORS, token.value);
    const operand = isOperator ? literalValue(tokens, from + 1, to) : UNKNOWN_VALUE;
    return operand === UNKNOWN_VALUE ? operand : UNARY_OPERATORS[token.value](operand);
  }
  if (token.type === TokenType.STRING || (token.type === TokenType.TEMPLATE && token.value.length > 0)) {
    return token.value;
  }
  if (token.type === TokenType.NUMBER) {
    return numberValue(token.value);
  }
  if (token.type === TokenType.REGEX) {
    return {};
  }
  return isName(token) && CONSTANTS.has(token.value) ? CONSTANTS.get(token.value) : UNKNOWN_VALUE;
}

/** Whether the expression in the range names nothing that a run could give a value, so that every run has the same one. */
function isConstant(tokens, start, end) {
  for (let k = start; k < end; k++) {
    const token = tokens[k];
    if (k > start && isName(token) && !token.property && ASSERTION_WORDS.has(token.value)) {
      const next = typeEnd(tokens, k + 1);
      k = next < 0 ? end : next - 1;
    } else if (isName(token) && !token.property && !CONSTANTS.has(token.value) && !WORD_OPERATORS.has(token.value)) {
      return false;
    }
  }
  return true;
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
  if (isName(prev) && (prev.value === 'from' || prev.value === 'import')) {
    return true;
  }
  if (stringIndex >= 2 && isPunctuator(prev, '(')) {
    const caller = tokens[stringIndex - 2];
    if (isName(caller) && (caller.value === 'require' || caller.value === 'import')) {
      return true;
    }
  }
  return false;
}

function detectFrameworkFromTokens(tokens, fallback) {
  for (let i = 0; i < tokens.length; i++) {
    const tok = tokens[i];
    if (tok.type === TokenType.STRING && isModuleImportTarget(tokens, i)) {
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

/** The parts of [start, limit) between the separators that stand in no brackets of their own; nothing after a last one. */
function splitAt(tokens, start, limit, isSeparator) {
  const parts = [];
  let from = start;
  for (let k = start; k < limit; k = skipBalanced(tokens, k)) {
    if (isSeparator(k)) {
      parts.push({ start: from, end: k });
      from = k + 1;
    }
  }
  if (from < limit) {
    parts.push({ start: from, end: limit });
  }
  return parts;
}

function splitAtCommas(tokens, start, limit) {
  return splitAt(tokens, start, limit, (k) => isPunctuator(tokens[k], ','));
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
      if (isName(first) || first.type === TokenType.STRING) {
        name = first.value;
      } else if (first.type === TokenType.NUMBER) {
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
 * Of two members with one name the last one counts, as at run time. A value with a name or a call in it is one that a run decides,
 * so the source does not turn the test off. Whatever might hide one of the two is refused: a computed key that is no text, a
 * spread, a method or an accessor, `skip` and `todo` without a value, an object literal that is only a part of the argument, and
 * a value that is the same in every run but is not worked out here (see literalValue).
 */
function optionsDisable(tokens, start, end, ctx) {
  const refuse = (index, why) => ctx.addProblem(`${ctx.placeOf(tokens[index])}: ${why}, because the options are read in the source`);
  if (!isTypeAssertion(tokens, skipBalanced(tokens, start), end)) {
    refuse(start, 'an object literal in the place of the options of a test must be the whole argument');
    return false;
  }
  const members = objectMembers(tokens, start);
  for (const member of members) {
    const isShorthand = member.end === member.start + 1 && isName(tokens[member.start]);
    if (member.isComputed) {
      refuse(member.start, "a computed key in the options of a test must be one text, such as ['skip']");
    } else if (member.valueStart < 0 && (!isShorthand || DISABLED_MODIFIERS.has(member.name))) {
      refuse(member.start, 'the options of a test must be written as names with values, such as { skip: true }');
    }
  }
  const last = new Map(members.filter((member) => member.valueStart >= 0).map((member) => [member.name, member]));
  const isMark = ({ name, valueStart, end: valueEnd }) => {
    const value = literalValue(tokens, valueStart, valueEnd);
    if (value !== UNKNOWN_VALUE) {
      return ctx.framework === 'node-test' ? value !== undefined && value !== false && value !== '' : Boolean(value);
    }
    if (isConstant(tokens, valueStart, valueEnd)) {
      refuse(valueStart, `the value of ${name} must be a literal, such as true or a text, or one that a run gives`);
    }
    return false;
  };
  return Array.from(DISABLED_MODIFIERS, (name) => last.get(name)).filter((member) => member !== undefined).map(isMark).includes(true);
}

/** Whether the '|' or the '&' at tokens[k] joins two types, and is no half of an operator between values. */
function joinsTypes(tokens, k) {
  const { value } = tokens[k] || {};
  return ['|', '&'].some((mark) => isPunctuator(tokens[k], mark)) && !(isPunctuator(tokens[k + 1], value) && tokens[k + 1].glued);
}

/**
 * Whether the '(' at tokens[open], where a type starts, opens the parameters of a function type, as TypeScript tells it from a type
 * in parentheses: `() => A`, `(x: A) => B`, but not `(() => A) => ...`.
 */
function startsFunctionType(tokens, open) {
  const { close } = tokens[open];
  const first = open + 1;
  if (!isArrow(tokens, close + 1)) {
    return false;
  }
  if (first === close || isPunctuator(tokens[first], '.')) {
    return true;
  }
  const isParameter = isName(tokens[first]) || isPunctuator(tokens[first], '{') || isPunctuator(tokens[first], '[');
  const after = skipBalanced(tokens, first);
  return isParameter && (after === close || [':', ',', '?', '='].some((mark) => isPunctuator(tokens[after], mark)));
}

/** The index after the type of TypeScript that starts at tokens[start], or -1 when the tokens end before it does. */
function typeEnd(tokens, start) {
  let comparisons = 0;
  let conditions = 0;
  let k = start;
  for (;;) {
    while (joinsTypes(tokens, k) || isPunctuator(tokens[k], '-') || (isName(tokens[k]) && TYPE_OPERATORS.has(tokens[k].value))) {
      k++;
    }
    k = typeArgumentsEnd(tokens, k);
    const token = tokens[k];
    if (token === undefined || (token.type === TokenType.PUNCTUATOR && token.close === undefined)) {
      return -1;
    }
    if (isPunctuator(token, '(') && startsFunctionType(tokens, k)) {
      // the type that the function gives back goes on after the arrow
      k = token.close + 3;
      continue;
    }
    k = typeSuffixEnd(tokens, skipBalanced(tokens, k));
    const next = tokens[k];
    if (isName(next) && TYPE_JOINERS.has(next.value) && !next.startsLine) {
      comparisons += Number(next.value === 'extends');
      k++;
    } else if (comparisons > 0 && isPunctuator(next, '?')) {
      comparisons--;
      conditions++;
      k++;
    } else if (conditions > 0 && isPunctuator(next, ':')) {
      conditions--;
      k++;
    } else if (!joinsTypes(tokens, k)) {
      return k;
    }
  }
}

/** The index after the names, the type arguments and the brackets that go on with the type that ends before tokens[start]. */
function typeSuffixEnd(tokens, start) {
  let k = start;
  for (;;) {
    const isImport = isPunctuator(tokens[k], '(') && isKeyword(tokens[k - 1], 'import');
    if (isPunctuator(tokens[k], '.') && isName(tokens[k + 1])) {
      k += 2;
    } else if (isImport || (isPunctuator(tokens[k], '[') && !tokens[k].startsLine)) {
      k = skipBalanced(tokens, k);
    } else if (typeArgumentsEnd(tokens, k) > k) {
      k = typeArgumentsEnd(tokens, k);
    } else {
      return k;
    }
  }
}

/** The name of the first parameter in the parentheses at tokens[open], after a `this` of TypeScript; null when it is no plain name. */
function firstParameter(tokens, open) {
  const parameters = splitTopLevelArgs(tokens, open, skipBalanced(tokens, open));
  const first = parameters[parameters.length > 0 && isKeyword(tokens[parameters[0].start], 'this') ? 1 : 0];
  return first !== undefined && isName(tokens[first.start]) ? tokens[first.start].value : null;
}

/**
 * The function that starts at tokens[start] and ends at the latest before tokens[end]: the name of its first parameter and its
 * body, from the index `body` to before `end`, either a block with its braces or the expression of an arrow function; null when
 * no function starts there. This alone says where a function is, for the callbacks of tests as for every other place.
 */
function extractCallbackInfo(tokens, start, end) {
  let k = start;
  if (isKeyword(tokens[k], 'async') && !isPunctuator(tokens[k + 1], '=')) {
    k++;
  }
  const isDeclared = isKeyword(tokens[k], 'function');
  if (isDeclared) {
    // function* name(param, ...)
    k += isPunctuator(tokens[k + 1], '*') ? 2 : 1;
    k += Number(isName(tokens[k]));
  }
  k = typeArgumentsEnd(tokens, k);
  if (k >= end) {
    return null;
  }
  let param = null;
  let after;
  if (isPunctuator(tokens[k], '(')) {
    param = firstParameter(tokens, k);
    after = skipBalanced(tokens, k);
    if (isPunctuator(tokens[after], ':') && !tokens[after].answers) {
      after = typeEnd(tokens, after + 1);
    }
  } else if (isName(tokens[k]) && !isDeclared) {
    param = tokens[k].value;
    after = k + 1;
  } else {
    return null;
  }
  const body = isDeclared ? after : after + 2;
  if (after < 0 || body >= end || !(isDeclared ? isPunctuator(tokens[body], '{') : isArrow(tokens, after))) {
    return null;
  }
  return { param, body, end: isPunctuator(tokens[body], '{') ? skipBalanced(tokens, body) : end };
}

/**
 * Whether the range is empty or plain type assertions of TypeScript, which change nothing at run time: `as` or `satisfies` and
 * one name, with its type arguments and `[]` after it. Any other type is not told from an operator, so it is none here.
 */
function isTypeAssertion(tokens, start, end) {
  let k = start;
  while (k < end) {
    if (!isName(tokens[k]) || !ASSERTION_WORDS.has(tokens[k].value) || k + 1 >= end || !isName(tokens[k + 1])) {
      return false;
    }
    k = typeArgumentsEnd(tokens, k + 2);
    while (k + 1 < end && isPunctuator(tokens[k], '[') && isPunctuator(tokens[k + 1], ']')) {
      k += 2;
    }
  }
  return k === Math.max(start, end);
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
    const value = typeArgumentsEnd(tokens, from);
    const valueEnd = skipBalanced(tokens, from);
    if (value > from && value < to) {
      range = { start: value, end: to };
    } else if (valueEnd < to && isTypeAssertion(tokens, valueEnd, to)) {
      range = { start: from, end: valueEnd };
    } else {
      return { start: from, end: to };
    }
  }
}

/**
 * The index of the '(' of the call `veridgerCase(...)` or `sdk.veridgerCase(...)` that the range is as a whole, or -1 when it is
 * anything else, also when more follows the call.
 */
function findVeridgerCaseCall(tokens, start, end) {
  let k = start;
  while (k + 2 < end && isName(tokens[k]) && tokens[k].value !== 'veridgerCase' && isPunctuator(tokens[k + 1], '.')) {
    k += 2;
  }
  if (isName(tokens[k]) && tokens[k].value === 'veridgerCase') {
    const open = skipTypeArguments(tokens, k + 1);
    if (open < end && isPunctuator(tokens[open], '(') && isTypeAssertion(tokens, skipBalanced(tokens, open), end)) {
      return open;
    }
  }
  return -1;
}

/** The index after the TypeScript type arguments `<...>` that start at tokens[k]; k itself for anything else. */
function typeArgumentsEnd(tokens, k) {
  return isPunctuator(tokens[k], '<') && tokens[k].typeClose !== undefined ? tokens[k].typeClose + 1 : k;
}

/** Whether the token is a template literal, with expressions in it or without. */
function isTemplate(token) {
  return token !== undefined && (token.type === TokenType.TEMPLATE || token.type === TokenType.STRING);
}

/** The index after the type arguments at tokens[k] when a call follows them (it.each<Row>(...)); k itself for anything else. */
function skipTypeArguments(tokens, k) {
  const next = typeArgumentsEnd(tokens, k);
  return isPunctuator(tokens[next], '(') || isTemplate(tokens[next]) ? next : k;
}

/**
 * What stands around every token, from one pass over all of them: the brackets, the bodies of functions and the arguments of calls.
 * Every question about the place of a token is answered from here.
 */
class Outline {
  constructor(tokens) {
    this.tokens = tokens;
    /** the index of the token that opens a pair, by the one that closes it */
    this.openerOf = new Map();
    /** The innermost region around each token, null at the top of the file; a token that opens or closes one stands outside of it. */
    this.regionOf = [];
    /** How many commas stand before each token right in its region: the place of an argument of a call. */
    this.argumentOf = [];
    /** The names that the file gives to functions. */
    this.functionNames = new Set();
    /** the places where the expression that is the body of an arrow function starts */
    this.expressionBodies = new Set();
    this._read();
  }

  /**
   * A region is a pair of brackets, or the expression that is the body of an arrow function. `open` is the index of the bracket or of
   * the first token of the expression.
   */
  static newRegion(open, parent, isBody, isExpression) {
    return { open, parent, isBody, isExpression, commas: 0, conditions: 0, callsTest: null };
  }

  _read() {
    const { tokens } = this;
    let region = null;
    let typesEnd = -1;
    tokens.forEach((token, k) => {
      while (region !== null && region.isExpression && this._endsExpression(region, k)) {
        region = region.parent;
      }
      if (region !== null && this.openerOf.has(k)) {
        region = region.parent;
      }
      if (this.expressionBodies.has(k)) {
        region = Outline.newRegion(k, region, true, true);
      }
      this.regionOf.push(region);
      this.argumentOf.push(region === null ? 0 : region.commas);
      typesEnd = Math.max(typesEnd, token.typeClose ?? -1);
      if (k > typesEnd) {
        this._readFunction(k, region);
        if (region !== null && isPunctuator(token, ',')) {
          region.commas++;
        }
      }
      if (token.close !== undefined) {
        this.openerOf.set(token.close, k);
        region = Outline.newRegion(k, region, Boolean(token.isBody), false);
      }
    });
  }

  /** Whether the expression of the region ended before tokens[k], which stands right in it. */
  _endsExpression(region, k) {
    const token = this.tokens[k];
    if (this.openerOf.has(k) || isPunctuator(token, ',') || isPunctuator(token, ';')) {
      return true;
    }
    if (isPunctuator(token, ':')) {
      region.conditions--;
      return region.conditions < 0;
    }
    region.conditions += Number(Boolean(token.asks));
    return k > region.open && token.atStatementStart && token.type !== TokenType.PUNCTUATOR;
  }

  /** Keeps what a function whose parameters or whose word `function` stand at tokens[k] says; a function type is none. */
  _readFunction(k, region) {
    const { tokens } = this;
    const isDeclared = isKeyword(tokens[k], 'function');
    const afterParameters = isPunctuator(tokens[k], '(') ? tokens[k].close + 1 : k + 1;
    const mayBeArrow = (isPunctuator(tokens[k], '(') && isPunctuator(tokens[afterParameters], ':'))
      || ((isPunctuator(tokens[k], '(') || isName(tokens[k])) && isArrow(tokens, afterParameters));
    const start = isDeclared || mayBeArrow ? this._startOfValue(k, region) : -1;
    const found = start < 0 ? null : extractCallbackInfo(tokens, k, tokens.length);
    if (found === null) {
      return;
    }
    if (!isPunctuator(tokens[found.body], '{')) {
      this.expressionBodies.add(found.body);
    }
    const name = isDeclared ? tokens[k + 1] : undefined;
    const given = isPunctuator(tokens[start - 1], '=') ? tokens[start - 2] : name;
    if (isName(given)) {
      this.functionNames.add(given.value);
    }
  }

  /** The start of the value whose parameters or first word stand at tokens[k], or -1 when they belong to a type. */
  _startOfValue(k, region) {
    const { tokens } = this;
    const typeOpen = (tokens[k - 1] || {}).typeOpen;
    const word = typeOpen === undefined ? k : typeOpen;
    const start = isKeyword(tokens[word - 1], 'async') ? word - 1 : word;
    const before = tokens[start - 1];
    let isType;
    if (isName(before)) {
      isType = !before.property && ASSERTION_WORDS.has(before.value);
    } else if (isPunctuator(before, ':')) {
      isType = !before.answers && !(region !== null && tokens[region.open].holds === FrameKind.OBJECT);
    } else if (isPunctuator(before, '|') || isPunctuator(before, '&')) {
      isType = !(isPunctuator(tokens[start - 2], before.value) && before.glued);
    } else {
      isType = isPunctuator(before, '<');
    }
    return isType ? -1 : start;
  }

  /** Whether the body of a function stands around tokens[k] and after tokens[from]: a run may place what is there somewhere else. */
  isInFunction(k, from) {
    for (let region = this.regionOf[k]; region !== null && region.open > from; region = region.parent) {
      if (region.isBody) {
        return true;
      }
    }
    return false;
  }

  /** The index of the innermost bracket that is open at tokens[k], or -1. */
  bracketAround(k) {
    let region = this.regionOf[k];
    while (region !== null && region.isExpression) {
      region = region.parent;
    }
    return region === null ? -1 : region.open;
  }

  /** Whether the region holds the arguments of a call. */
  isCall({ open, isExpression }) {
    return !isExpression && isPunctuator(this.tokens[open], '(') && this._isCallable(this.tokens[open - 1]);
  }

  /** Whether a bracket after the token goes on with the value that ends there; a '>' may end the types of a call. */
  _isCallable(token) {
    return token !== undefined && (token.operand || token.typeOpen !== undefined);
  }

  /** The name right before the '(' of a call, as in `name(` or `x.name<T>?.(`; undefined when something else is called. */
  nameOfCall({ open }) {
    const { tokens } = this;
    let k = (tokens[open - 1].typeOpen ?? open) - 1;
    k = isPunctuator(tokens[k], '.') && isPunctuator(tokens[k - 1], '?') ? k - 2 : k;
    return isName(tokens[k]) ? tokens[k].value : undefined;
  }

  /**
   * Whether the region holds the arguments of a call that starts with the name of a test function, whatever stands between: `test(`,
   * `t.test(`, `it.each(rows)(`, `test.each<T>`...`(`, `test['skip'](` or `(0, test)(`.
   */
  isTestCall(region) {
    if (region.callsTest === null) {
      region.callsTest = this.isCall(region) && this._namesTest(region.open - 1);
    }
    return region.callsTest;
  }

  /** Whether a name of a test function stands right in the parentheses at tokens[open]. */
  _holdsTestName(open) {
    const { tokens } = this;
    for (let k = open + 1; k < tokens[open].close; k = skipBalanced(tokens, k)) {
      if (isName(tokens[k]) && TEST_NAMES.has(tokens[k].value)) {
        return true;
      }
    }
    return false;
  }

  /** Whether what is called, which ends at tokens[end], starts with the name of a test function. */
  _namesTest(end) {
    const { tokens } = this;
    let k = end;
    while (k >= 0) {
      const token = tokens[k];
      const open = this.openerOf.get(k);
      if (token.typeOpen !== undefined) {
        k = token.typeOpen - 1;
      } else if (open !== undefined) {
        if (isPunctuator(tokens[open], '(') && !this._isCallable(tokens[open - 1])) {
          return this._holdsTestName(open);
        }
        k = open - 1;
      } else if (isPunctuator(token, '.') && token.operand) {
        k -= isPunctuator(tokens[k - 1], '?') ? 2 : 1;
      } else if (isName(token)) {
        if (TEST_NAMES.has(token.value)) {
          return true;
        }
        if (!isPunctuator(tokens[k - 1], '.') || !tokens[k - 1].operand) {
          return false;
        }
        k--;
      } else if (token.type === TokenType.STRING) {
        k--;
      } else {
        return false;
      }
    }
    return false;
  }
}

/**
 * The call of a test or a suite whose name is at tokens[i], with what the words after the name say: `open` is the '(' before its
 * title. Null when nothing is called there. `headings` are the column names of a tagged-template table of rows, else null.
 */
function readTestHead(tokens, i) {
  let disabled = DISABLED_CALLEES.has(tokens[i].value);
  let each = false;
  let headings = null;
  let open = skipTypeArguments(tokens, i + 1);
  while (isPunctuator(tokens[open], '.') && isName(tokens[open + 1]) && CHAIN_MODIFIERS.has(tokens[open + 1].value)) {
    const modifier = tokens[open + 1].value;
    disabled = disabled || DISABLED_MODIFIERS.has(modifier);
    each = each || ROW_MODIFIERS.has(modifier);
    open = skipTypeArguments(tokens, open + 2);
    const hasArguments = isPunctuator(tokens[open], '(') && MODIFIERS_WITH_ARGUMENTS.has(modifier);
    const isTagged = modifier === 'each' && isTemplate(tokens[open]);
    if (isTagged) {
      headings = tableHeadings(tokens[open].value);
    }
    if (hasArguments || isTagged) {
      open = skipTypeArguments(tokens, skipBalanced(tokens, open));
    }
  }
  const isDefinition = isKeyword(tokens[i - 1], 'function');
  return isPunctuator(tokens[open], '(') && !isDefinition ? { open, disabled, each, headings } : null;
}

/** The column names in the first line of a tagged-template table, without any space, as jest-each reads them. */
function tableHeadings(text) {
  const line = text.split('\n').find((written) => written.trim().length > 0) || '';
  return line.replace(/\s/g, '').split('|');
}

/**
 * The arguments after the title of a test or a suite, where its runner takes them: the options, which are object literals, and the
 * callback. `caseCall` is the '(' of the veridgerCase call that the callback is, or -1. Only the first argument after the title
 * and the one after the options can be the callback: a runner passes over any other, and so nothing is read there.
 */
function readArguments(tokens, open, ctx) {
  const isWritten = ({ start, end }) => isPunctuator(tokens[start], '.') || findVeridgerCaseCall(tokens, start, end) >= 0
    || extractCallbackInfo(tokens, start, end) !== null;
  const isFunction = (arg) => isWritten(arg)
    || (arg.end === arg.start + 1 && isName(tokens[arg.start]) && ctx.outline.functionNames.has(tokens[arg.start].value));
  const args = splitTopLevelArgs(tokens, open, skipBalanced(tokens, open))
    .map((arg) => withoutAssertion(tokens, arg.start, arg.end)).filter((arg) => arg.start < arg.end);
  // a suite may have no title
  const hasTitle = args.length > 0 && !isPunctuator(tokens[args[0].start], '{') && !isWritten(args[0]);
  const [first, second] = args.slice(Number(hasTitle));
  const isObject = (arg) => arg !== undefined && isPunctuator(tokens[arg.start], '{');
  const callback = second !== undefined && !isFunction(first) ? second : first;
  return {
    // Vitest takes the options after the callback as well
    options: [first, ctx.framework === 'vitest' ? second : undefined].filter(isObject),
    callback,
    caseCall: callback === undefined ? -1 : findVeridgerCaseCall(tokens, callback.start, callback.end)
  };
}

/** The arguments of a call of veridgerCase, without the parentheses and the type assertions around each. */
function argumentsOfCase(tokens, open) {
  return splitTopLevelArgs(tokens, open, skipBalanced(tokens, open)).map((arg) => withoutAssertion(tokens, arg.start, arg.end));
}

/** The function that the callback is or that its veridgerCase call takes; null when it is not written there. */
function functionOf(tokens, { callback, caseCall }) {
  const written = caseCall < 0 ? callback : argumentsOfCase(tokens, caseCall)[1];
  return written === undefined ? null : extractCallbackInfo(tokens, written.start, written.end);
}

/** Whether the name at tokens[i] is one of a test function: `test`, or, in the body of a test, `t.test` of its own parameter. */
function isTestName(tokens, i, receiver) {
  if (!isName(tokens[i])) {
    return false;
  }
  const isMember = (k) => isPunctuator(tokens[k - 1], '.') && tokens[k - 1].operand;
  if (receiver === null) {
    return !isMember(i) && (SUITE_NAMES.has(tokens[i].value) || TEST_NAMES.has(tokens[i].value));
  }
  return tokens[i].value === 'test' && isMember(i) && isName(tokens[i - 2]) && tokens[i - 2].value === receiver && !isMember(i - 2);
}

/**
 * Finds the test calls in tokens[start, end); with a `receiver` only its subtests. `frames` holds what is around them: a describe, or a
 * test with subtests. A frame or a test is `floating` when its title cannot be read or a function stands between it and the frame
 * around it: a run gives its tests more titles than the source shows. `from` is the index after which the tokens belong to the frame.
 */
function scanTokenRange(tokens, { start, end, receiver }, frames, ctx, outTests) {
  const from = frames.length > 0 ? frames[frames.length - 1].from : -1;
  for (let i = start; i < end; i++) {
    const head = isTestName(tokens, i, receiver) ? readTestHead(tokens, i) : null;
    if (head === null) {
      continue;
    }
    ctx.firstTestCall = Math.min(ctx.firstTestCall, i);
    ctx.testCalls.add(head.open);
    const callEnd = skipBalanced(tokens, head.open);
    const [titleArg] = splitTopLevelArgs(tokens, head.open, callEnd);
    const written = titleArg ? stringLiteral(tokens, titleArg.start, titleArg.end) : null;
    const title = written !== null && written.trim().length > 0 ? written.trim() : null;
    const call = {
      ...head, title, floating: ctx.outline.isInFunction(i, from), disabled: head.disabled || frames.some((frame) => frame.disabled)
    };
    if (receiver === null && SUITE_NAMES.has(tokens[i].value)) {
      scanSuite(tokens, call, frames, ctx, outTests);
      i = callEnd - 1;
    } else if (title !== null) {
      scanTest(tokens, call, frames, ctx, outTests);
      i = callEnd - 1;
    } else {
      // a test without a title that can be read is not listed, but it has a body as any other
      ctx.addTestBody(functionOf(tokens, readArguments(tokens, head.open, ctx)));
    }
  }
}

function scanSuite(tokens, { open, title, floating, disabled, each, headings }, frames, ctx, outTests) {
  const end = skipBalanced(tokens, open);
  const given = readArguments(tokens, open, ctx);
  if (given.caseCall >= 0) {
    ctx.readCalls.add(given.caseCall);
    ctx.markedSuites.push({ title, open: given.caseCall, start: open, end });
    ctx.addProblem(`${testName(ctx.file, titlesOf(frames, title))}: veridgerCase belongs on a test and not on a `
      + 'describe: write the number on each test');
  }
  const callback = functionOf(tokens, given);
  const isOff = given.options.map((arg) => optionsDisable(tokens, arg.start, arg.end, ctx)).includes(true);
  const frame = {
    title, floating: title === null || floating, disabled: disabled || isOff, each, headings, from: callback === null ? open : callback.body
  };
  scanTokenRange(tokens, { start: open + 1, end: end - 1, receiver: null }, [...frames, frame], ctx, outTests);
}

function scanTest(tokens, { open, title, floating, disabled, each, headings }, frames, ctx, outTests) {
  const problems = [];
  const given = readArguments(tokens, open, ctx);
  const isOff = given.options.map((arg) => optionsDisable(tokens, arg.start, arg.end, ctx)).includes(true);
  const caseIds = given.caseCall < 0 ? [] : readCaseCall(tokens, given.caseCall, ctx, problems);
  const entry = testEntry(ctx, frames, { title, each, headings, floating, caseIds, disabled: disabled || isOff, open });
  if (caseIds.length > 0 && entry.each && entry.literal === 0) {
    problems.push('the title of a numbered test with rows needs a text beside the placeholders, to know its rows by');
  }
  const callback = functionOf(tokens, given);
  ctx.addTestBody(callback);
  const subtests = [];
  if (callback !== null && callback.param !== null) {
    const frame = { title, floating, disabled: entry.disabled, each, headings, from: callback.body };
    scanTokenRange(tokens, { start: callback.body, end: callback.end, receiver: callback.param }, [...frames, frame], ctx, subtests);
  }
  if (caseIds.length > 0 && subtests.some((subtest) => subtest.caseIds.length > 0)) {
    problems.push('a test with a number has a subtest with a number: the subtests are results of the test around them, so '
      + 'write the numbers on one level');
  }
  problems.forEach((problem) => ctx.addProblem(`${entry.name}: ${problem}`));
  // the subtests of a numbered test are its results
  outTests.push(...(subtests.length > 0 && caseIds.length === 0 ? subtests : [entry]));
}

/** The numbers in the veridgerCase call of a test; what is wrong with them is added to `problems`. */
function readCaseCall(tokens, open, ctx, problems) {
  ctx.readCalls.add(open);
  const args = argumentsOfCase(tokens, open);
  if (args.length !== 2) {
    problems.push('veridgerCase takes two arguments, the test case numbers and the callback of the test');
    return [];
  }
  try {
    return literalCaseIds(tokens, args[0].start, args[0].end);
  } catch (refused) {
    problems.push(refused.message);
    return [];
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
function testEntry({ file, framework }, suiteStack, { title, each, headings, floating, caseIds, disabled, open }) {
  const titled = [...suiteStack.filter((frame) => frame.title !== null), { title, each, headings }];
  const firstEach = titled.findIndex((frame) => frame.each);
  const titles = titled.map((frame) => frame.title);
  return {
    name: testName(file, titles),
    titles,
    // a runner fills in only the titles that have rows of their own; any other title stands as it is written
    patterns: titled.map((frame) => (frame.each ? templatePattern(frame, framework) : exactPattern(frame.title))),
    each: firstEach >= 0,
    literal: firstEach >= 0 ? titled.slice(firstEach).reduce((sum, frame) => sum + literalLength(frame, framework), 0) : 0,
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
 * The placeholders of a `.each`/`.for` title, each matched at `lastIndex`.
 *
 * Vitest has one rule for every table: `%%`, the printf placeholders (%s %d %i %f %j %o %O %# %c), `%$` for the number of the
 * row from 1, `$#` for its index, `$0` and `$1.name` for an element of an array row and `$name.path` for a member of an object
 * row; it reads a dot that no name follows as a part of the path.
 *
 * Jest (jest-each 29.7 and 30.5: bind, table/array, table/interpolation) fills a title in one of two ways, never both:
 * - a tagged-template table replaces `$heading` with every letter, digit, '_' and '.' after it, and `$#`; '%' is fixed text;
 * - an array table with a printf placeholder (%s %d %i %f %j %o %O %p %#) in the title formats the row: `$name` is fixed text;
 * - an array table without one replaces `$key` of object rows as above. The source does not show the keys, and rows that are
 *   arrays leave the text as written, which "any text" covers as well.
 * `%%` stands for '%' in both array forms. `%$` is filled by Jest 30 and left as written by Jest 29, and `%c` is eaten by the
 * util.format call of a printf title.
 */
const PLACEHOLDERS = {
  vitest: /%%|%[sdifjoOc#$]|\$(?:#|\d+(?:\.[A-Za-z_$][\w$]*)*|[A-Za-z_][\w$.]*)/y,
  jestPrintf: /%%|%[sdifjoOpc#$]/y,
  jestKeys: /%%|%\$|\$(?:#|[\p{L}\p{N}_$]+[.\w]*)/uy
};

function placeholdersOf(title, framework, headings) {
  if (framework === 'vitest') {
    return PLACEHOLDERS.vitest;
  }
  if (headings) {
    const keys = headings.filter((key) => key.length > 0).map((key) => key.replace(/[\\^$.*+?()[\]{}|]/g, '\\$&'));
    return new RegExp(keys.length > 0 ? `\\$(?:#|(?:${keys.join('|')})[.\\w]*)` : '\\$#', 'y');
  }
  return /%[sdifjoOp#]/.test(title.replaceAll('%%', '')) ? PLACEHOLDERS.jestPrintf : PLACEHOLDERS.jestKeys;
}

/** The fixed texts of a `.each`/`.for` title between its placeholders: a placeholder stands for any text, `%%` for one '%'. */
function templateSegments({ title, headings }, framework) {
  const pattern = placeholdersOf(title, framework, headings);
  const segments = [];
  let current = '';
  for (let k = 0; k < title.length; k++) {
    const found = matchAt(pattern, title, k);
    if (found === null) {
      current += title[k];
      continue;
    }
    if (found === '%%') {
      current += '%';
    } else {
      segments.push(current);
      current = '';
    }
    k += found.length - 1;
  }
  segments.push(current);
  return segments;
}

/**
 * Returns a matcher for a `.each`/`.for` title where test(name) is true when name matches the title with any text for each placeholder.
 * It finds the fixed texts in order, each at its first position after the previous one, which suffices for wildcard placeholders.
 * Matching therefore runs in linear time for each fixed text, without backtracking.
 */
function templatePattern(frame, framework) {
  const segments = templateSegments(frame, framework);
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

/** The number of characters of a title under rows that are not placeholders. */
function literalLength(frame, framework) {
  const fixed = frame.each ? templateSegments(frame, framework).join('') : frame.title;
  return fixed.replace(/\s+/g, '').length;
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
    /** The first test of each title path, built at the first search, when all tests are read; see find. */
    this._exact = null;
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
    const exact = this._byTitles().get(JSON.stringify(titles));
    if (exact) {
      return exact;
    }
    const placed = this.tests.filter((entry) => !entry.floating && entry.titles.length === titles.length);
    const rows = placed.filter((entry) => entry.literal > 0 && entry.patterns.every((pattern, k) => pattern.test(titles[k])));
    const weigh = (entry) => entry.titles.length * manifest.MAX_NAME_BYTES + Math.min(entry.literal, manifest.MAX_NAME_BYTES - 1);
    return this._best(rows, (entry) => entry.literal, titles)
      || this._best(this.tests.filter((entry) => entry.floating && (!entry.each || entry.literal > 0)
        && matchesFloating(entry, titles)), weigh, titles);
  }

  /** The tests that stand where their titles say, by these titles; a run of each result finds its test here at once. */
  _byTitles() {
    if (this._exact === null) {
      this._exact = new Map();
      for (const entry of this.tests) {
        const key = JSON.stringify(entry.titles);
        if (!entry.floating && !this._exact.has(key)) {
          this._exact.set(key, entry);
        }
      }
    }
    return this._exact;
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
  let kindCalls = 0;
  for (let k = 0; k < tokens.length; k++) {
    const tok = tokens[k];
    if (isLostNumber(tokens, k, ctx)) {
      source.addProblem(`${ctx.placeOf(tok)}: the number ${tok.value} is in a call that is not veridgerCase by its name, so it would be `
        + 'lost: the numbers are read in the source');
    }
    if (!SDK_NAMES.has(tok.value) || !isMention(tokens, k)) {
      continue;
    }
    const isKind = tok.value === 'veridgerKind';
    const open = isName(tok) && !isKeyword(tokens[k - 1], 'function') ? skipTypeArguments(tokens, k + 1) : -1;
    const isCall = isPunctuator(tokens[open], '(');
    if (isCall && isKind) {
      let head = k;
      while (head >= 2 && isPunctuator(tokens[head - 1], '.') && isName(tokens[head - 2])) {
        head -= 2;
      }
      kindCalls++;
      readKindCall(tokens, { head, open, isInside: ctx.outline.regionOf[k] !== null, isFirst: kindCalls === 1 }, ctx, source);
    } else if (ctx.readCalls.has(open) || isInTestBody(k, ctx)) {
      // read with its test, or no word about a test
    } else if (isCall) {
      source.addProblem(`${ctx.placeOf(tok)}: a call of veridgerCase must be the whole callback argument of a test, whose title is a text`);
    } else if (!keepsName(tokens, k, ctx.outline.bracketAround(k), ctx)) {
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
function refuseHiddenUses(tokens, ctx, source) {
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
    if (use !== SdkUse.NAMED && !isInTestBody(start, ctx)) {
      refuse(start, use);
    }
  }
  tokens.forEach((token, k) => {
    const held = isName(token) ? names.get(token.value) : undefined;
    if (held === undefined || held.places.has(k) || !(held.isSdk || giveSdk.has(token.value)) || !standsForValue(tokens, k)) {
      return;
    }
    const use = useOfModule(tokens, k, k + 1, ctx);
    if ((use === SdkUse.COMPUTED || (use === SdkUse.WHOLE && held.isSdk)) && !isInTestBody(k, ctx)) {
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
    if (token.type === TokenType.STRING && isKeyword(tokens[k - 1], 'from')) {
      importedNames(tokens, k).forEach((name) => hold(name, SDK_FILE_RE.test(token.value)));
    }
    if (!isName(token) || !MODULE_LOADERS.has(token.value) || !isPunctuator(tokens[k + 1], '(')) {
      return;
    }
    const end = skipBalanced(tokens, k + 1);
    const isSdk = tokens.slice(k + 2, end - 1).some(({ type, value }) => type === TokenType.STRING && SDK_FILE_RE.test(value));
    let start = k;
    while (isPunctuator(tokens[start - 1], '.') && isName(tokens[start - 2])) {
      start -= 2;
    }
    const isAwaited = isKeyword(tokens[start - 1], 'await');
    start = isAwaited ? start - 1 : start;
    const { from, to } = wholeValue(tokens, start, end);
    const target = isAssignment(tokens, from - 1) && endsValue(tokens, to) ? declaredBefore(tokens, from - 1, ctx) : -1;
    if (target >= 0 && isName(tokens[target])) {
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
    if (isName(tokens[i]) && !isTypeWord && (isWhole || isKeyword(before, 'import'))) {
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
    if (isName(tokens[to]) && ASSERTION_WORDS.has(tokens[to].value) && !tokens[to].atStatementStart) {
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
    end = skipBalanced(tokens, end);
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
    k = ctx.outline.openerOf.get(k) ?? k;
    const before = tokens[k - 1];
    const isDeclared = before !== undefined && isKeyword(before,
      before.value) && (DECLARED_BY.has(before.value) || before.value === 'import');
    if (isDeclared || isPunctuator(before, ',')) {
      const after = skipBalanced(tokens, k);
      const isTarget = isName(tokens[k]) || isPunctuator(tokens[k], '{');
      return isTarget && (after === equals || isPunctuator(tokens[after], ':')) ? k : -1;
    }
    if (before === undefined || isPunctuator(before, ';') || tokens[k].atStatementStart) {
      return -1;
    }
  }
  return -1;
}

/** A text that starts as the number of a test case does, also one that is wrong or is put together at run time. */
const NUMBER_START_RE = /^[A-Z][A-Z0-9_]{0,31}-TC-/;

/**
 * Whether the text at tokens[k] is a test case number that nobody reads, though it stands where a number is given to a test. Every
 * number in the source is looked at, and these are the places where one says nothing of a test: the call of veridgerCase, which has
 * checks of its own, a title, the rows of a test, its options, the body of a test, and any data or call that takes no function.
 * Whatever else holds one is refused, whichever function it calls: `test('t', other('SHOP-TC-UNIT-0001', () => {}))`.
 */
function isLostNumber(tokens, k, ctx) {
  const { type, value } = tokens[k];
  if ((type !== TokenType.STRING && type !== TokenType.TEMPLATE) || !NUMBER_START_RE.test(value)) {
    return false;
  }
  const { outline } = ctx;
  let call = null;
  let isInObject = false;
  let argument = outline.argumentOf[k];
  for (let region = outline.regionOf[k]; region !== null; region = region.parent) {
    if (region.isBody) {
      if (isBodyInTest(region, ctx)) {
        return false;
      }
      break;
    }
    if (ctx.testCalls.has(region.open) || outline.isTestCall(region)) {
      if (ROW_MODIFIERS.has(outline.nameOfCall(region))) {
        return false;
      }
      if (argument > 0) {
        return call !== null || !isInObject;
      }
      break;
    }
    if (outline.isCall(region)) {
      if (outline.nameOfCall(region) !== 'veridgerCase') {
        call = call || region;
      } else if (argument === 0) {
        return false;
      }
    }
    isInObject = isInObject || isPunctuator(tokens[region.open], '{');
    argument = outline.argumentOf[region.open];
  }
  return call !== null && takesFunction(tokens, call.open);
}

/** Whether an argument of the call is a function that is written there. */
function takesFunction(tokens, open) {
  return splitTopLevelArgs(tokens, open, skipBalanced(tokens, open)).map((arg) => withoutAssertion(tokens, arg.start, arg.end))
    .some((arg) => arg.start < arg.end && extractCallbackInfo(tokens, arg.start, arg.end) !== null);
}

/** Whether tokens[k], whose value is a name of the SDK, stands for it: a name, or a text that is a key (`sdk['name']`). */
function isMention(tokens, k) {
  if (tokens[k].type !== TokenType.STRING) {
    return isName(tokens[k]);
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

/** Whether the region is the body of a test, or one of a function in there. */
function isBodyInTest(body, ctx) {
  for (let region = body; region !== null; region = region.parent) {
    if (region.isBody && ctx.testBodies.has(region.open)) {
      return true;
    }
  }
  return false;
}

/** Whether tokens[k] stands in the body of a test, which says nothing of the test, and not in the arguments of a test in there. */
function isInTestBody(k, ctx) {
  for (let region = ctx.outline.regionOf[k]; region !== null; region = region.parent) {
    if (region.isBody) {
      return isBodyInTest(region, ctx);
    }
    if (ctx.outline.isTestCall(region)) {
      return false;
    }
  }
  return false;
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
      const called = ctx.outline.openerOf.get(head - 2);
      head = called === undefined ? head - 2 : called - 1;
    }
    const next = tokens[k + 1];
    return isPunctuator(tokens[head - 1], '=') && isDeclared(head - 2) && tokens[head - 2].value === name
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
    return isName(last) && last.value === name && !tokens.slice(part.start, part.end).some((token) => isPunctuator(token, '='));
  }
  // `{ x: other }` may be a pattern that gives the name another one
  const isOtherName = isName(tokens[k + 2]) && (k + 3 === part.end || isAssigned(k + 3));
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
  // the statement after a label, an `else` or the head of a loop belongs to them; only after a whole one it stands alone
  const isConditional = before !== undefined && before.opensStatement && !isPunctuator(before, ';') && !isPunctuator(before, '}');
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
  const text = withoutByteOrderMark(source || '');
  const tokens = tokenize(text, filePath);
  const framework = opts.framework || detectFrameworkFromTokens(tokens, 'jest');
  const found = new SourceTests(file, framework);
  const lineOf = lineFinder(text);
  const testBodies = new Set();
  const ctx = {
    framework,
    file,
    outline: new Outline(tokens),
    addProblem: (problem) => found.addProblem(problem),
    /** the file and the line of a token */
    placeOf: (token) => `${file}:${lineOf(token.start)}`,
    markedSuites: found.markedSuites,
    /** the '(' before the titles of the tests and the suites that were found */
    testCalls: new Set(),
    /** the '(' of the calls of veridgerCase that a test or a describe has read */
    readCalls: new Set(),
    /** where the bodies of the callbacks of tests start */
    testBodies,
    addTestBody: (callback) => {
      if (callback !== null) {
        testBodies.add(callback.body);
      }
    },
    firstTestCall: Number.POSITIVE_INFINITY
  };
  scanTokenRange(tokens, { start: 0, end: tokens.length, receiver: null }, [], ctx, found.tests);
  found.firstTestCall = ctx.firstTestCall;
  refuseHiddenUses(tokens, ctx, found);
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
    return new TextDecoder('utf-8', { fatal: true }).decode(manifest.readPlainFileSync(file, WHOLE_FILE));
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
      walkDirectory(resolved, extensions, found);
    }
  }
  found.sort((a, b) => (a < b ? -1 : a > b ? 1 : 0));
  return found;
}

/** The folders still to enter are in a list, so that no depth of folders ends the walk; the caller sorts what is found. */
function walkDirectory(top, extensions, out) {
  const folders = [top];
  while (folders.length > 0) {
    walkEntries(folders.pop(), extensions, out, folders);
  }
}

function walkEntries(dir, extensions, out, folders) {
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
        folders.push(full);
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
  // after a `--` everything is a file, whatever its name starts with
  const endOfOptions = argv.includes('--') ? argv.indexOf('--') : argv.length;
  const inputs = [];
  const given = new Set();

  for (const arg of argv.slice(0, endOfOptions)) {
    const name = /^--[^=]+=/.exec(arg)?.[0];
    if (name !== undefined && given.has(name)) {
      throw new Error(`an option given twice: ${JSON.stringify(arg)}`);
    }
    given.add(name);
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
  inputs.push(...argv.slice(endOfOptions + 1));

  if (filesFrom) {
    const safeFilesFrom = manifest.validateSafePath(filesFrom, '--files-from path');
    manifest.rejectLinksAlongPath(safeFilesFrom);
    let content;
    try {
      content = new TextDecoder('utf-8', { fatal: true })
        .decode(manifest.readPlainFileSync(safeFilesFrom, WHOLE_FILE));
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
 * A relative path starts at the current folder, as one that is an argument of its own does.
 */
function readNulSeparatedList(listPath) {
  const safeList = manifest.validateSafePath(listPath, '--files0-from path');
  manifest.rejectLinksAlongPath(safeList);
  let content;
  try {
    content = new TextDecoder('utf-8', { fatal: true })
      .decode(manifest.readPlainFileSync(safeList, WHOLE_FILE));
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
    process.exitCode = 2;
  }
}

module.exports = {
  TokenType,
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
