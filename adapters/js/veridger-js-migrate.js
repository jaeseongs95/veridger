// SPDX-License-Identifier: AGPL-3.0-or-later
'use strict';

// Reads the test sources of a project of Veridger 17 for `ledger-cli tests-migrate plan`, which carries this file and runs it:
// what the old veridgerCase({ kind, testRef, ... }, fn) says of each test, and the places where the kind and the number of the
// test belong now. It changes nothing. A place counts UTF-16 units from the start of the text, without a byte order mark; in the
// text of an edit, $KIND and $CASE stand for the kind and the number.

const path = require('node:path');
const manifest = require('./veridger-manifest.js');
const {
  TokenType, discoverInSource, extractCallbackInfo, findVeridgerCaseCall, isBracketed, isKeyword, isPunctuator, objectMembers,
  readNulSeparatedList, readSource, skipBalanced, splitTopLevelArgs, stringLiteral, tokenize, unwrapParentheses
} = require('./veridger-js-discover.js');

const CASE_NAME = 'veridgerCase';
const KIND_NAME = 'veridgerKind';
const DECLARATIONS = ['const', 'let', 'var'];

/** The arguments of a call without the parentheses around each. */
function argumentsOf(tokens, open) {
  return splitTopLevelArgs(tokens, open, skipBalanced(tokens, open))
    .map((arg) => unwrapParentheses(tokens, arg.start, arg.end))
    .filter((arg) => arg.start < arg.end);
}

/**
 * The text of a member of the old metadata: undefined when it is not there, null when only a run can tell it. Of a name that is
 * written twice JavaScript takes the last value.
 */
function memberText(tokens, members, name) {
  const member = members.findLast((candidate) => candidate.name === name);
  if (member === undefined) {
    return undefined;
  }
  const text = member.valueStart < 0 ? null : stringLiteral(tokens, member.valueStart, member.end);
  return text !== null && text.trim() === '' ? undefined : text;
}

/** What the source says of one test, and the edits that give it a number. */
function readTest(tokens, entry, holder, isOnlyOne) {
  const test = {
    name: entry.name, holders: [holder.key], refs: [entry.titles.join(' ')], declaredRef: false, kind: null,
    caseIds: entry.caseIds, marked: false, edits: [], refusal: null
  };
  const args = argumentsOf(tokens, entry.open).slice(1);
  const marked = args.map((arg) => findVeridgerCaseCall(tokens, arg.start, arg.end)).find((open) => open >= 0);
  if (marked === undefined) {
    const callback = args.find((arg) => extractCallbackInfo(tokens, arg.start, arg.end) !== null);
    if (callback === undefined) {
      test.refusal = 'its callback is not a function written in the call';
    } else {
      test.edits = [insertion(tokens[callback.start].start, `${CASE_NAME}('$CASE', `), insertion(tokens[callback.end - 1].end, ')')];
    }
  } else if (entry.caseIds.length === 0) {
    test.marked = true;
    readOldMarker(tokens, marked, test, holder);
  }
  if (test.refusal === null && !isOnlyOne) {
    test.refusal = 'another test of the file has the same name: give them different titles';
  } else if (test.refusal === null && entry.each && entry.literal === 0) {
    test.refusal = 'its title has no text beside the placeholders of its rows';
  }
  return test;
}

function readOldMarker(tokens, open, test, holder) {
  const args = argumentsOf(tokens, open);
  if (args.length !== 2 || !isBracketed(tokens, args[0].start, args[0].end, '{')) {
    test.refusal = 'its veridgerCase holds neither numbers nor an object that can be read in the source';
    return;
  }
  const members = objectMembers(tokens, args[0].start);
  const testRef = memberText(tokens, members, 'testRef');
  const kind = memberText(tokens, members, 'kind');
  const isWritten = members.every((member) => member.name !== null);
  if (testRef === null || !isWritten) {
    test.refusal = 'the testRef of its veridgerCase is not a text written there';
  } else if (testRef !== undefined) {
    test.refs = [testRef];
    test.declaredRef = true;
  }
  if (kind === null || !isWritten) {
    holder.refusal = `the kind that ${test.name} declares is not a text written there`;
  } else if (kind !== undefined) {
    test.kind = kind.trim();
  }
  test.edits = [{ start: tokens[args[0].start].start, end: tokens[args[0].end - 1].end, text: "'$CASE'" }];
}

function insertion(at, text) {
  return { start: at, end: at, text };
}

/** The old marker of a describe: taking it off leaves its callback. */
function readMarkedSuite(tokens, suite, file, tests) {
  let head = suite.open - 1;
  while (tokens[head].value !== CASE_NAME) {
    head--;
  }
  while (isPunctuator(tokens[head - 1], '.')) {
    head -= 2;
  }
  const callback = argumentsOf(tokens, suite.open)[1];
  const edits = callback === undefined ? [] : [
    { start: tokens[head].start, end: tokens[callback.start].start, text: '' },
    { start: tokens[callback.end - 1].end, end: tokens[skipBalanced(tokens, suite.open) - 1].end, text: '' }
  ];
  const inside = tests.flatMap((entry, k) => (entry.open > suite.start && entry.open < suite.end ? [k] : []));
  return { name: suite.title === null ? file : `${file} > ${suite.title}`, edits, tests: inside };
}

/**
 * The modules that the statement at tokens[start] takes, or null when it is no import and no declaration with a `require`: the
 * index of its last token, and for each module its name, whether it comes with an `import`, and the '{' of the names it gives
 * (-1 for none). One declaration may take several modules, each with a declarator of its own.
 */
function importAt(tokens, start) {
  const isModule = isKeyword(tokens[start], 'import') && !isPunctuator(tokens[start + 1], '(') && !isPunctuator(tokens[start + 1], '.');
  const isDeclaration = DECLARATIONS.some((word) => isKeyword(tokens[start], word));
  if (!isModule && !isDeclaration && !isKeyword(tokens[start], 'require')) {
    return null;
  }
  const commas = [];
  let limit = start;
  while (limit < tokens.length && !isPunctuator(tokens[limit], ';') && (limit === start || !startsStatement(tokens[limit]))) {
    if (isPunctuator(tokens[limit], ',')) {
      commas.push(limit);
    }
    limit = skipToken(tokens, limit);
  }
  const end = limit < tokens.length && isPunctuator(tokens[limit], ';') ? limit : limit - 1;
  let modules;
  if (isModule) {
    modules = [moduleOfImport(tokens, start, limit)];
  } else {
    const starts = [isDeclaration ? start + 1 : start, ...commas.map((comma) => comma + 1)];
    modules = starts.map((from, k) => moduleOfDeclarator(tokens, from, k < commas.length ? commas[k] : limit));
  }
  const found = modules.filter((taken) => taken !== null).map((taken) => ({ ...taken, end, isModule }));
  return found.length === 0 ? null : { end, modules: found };
}

/** The index after a token, or after its closing bracket when it opens one. */
function skipToken(tokens, index) {
  return tokens[index].close === undefined ? index + 1 : skipBalanced(tokens, index);
}

function moduleOfImport(tokens, start, limit) {
  let brace = -1;
  for (let k = start; k < limit; k = skipToken(tokens, k)) {
    if (tokens[k].type === TokenType.STRING) {
      return { specifier: tokens[k].value, brace };
    }
    if (isPunctuator(tokens[k], '{')) {
      brace = k;
    }
  }
  return null;
}

/** The module of `<names> = require('<module>')`, or of a call alone. The names are those of the module only when nothing follows it. */
function moduleOfDeclarator(tokens, start, limit) {
  for (let k = start; k < limit; k = skipToken(tokens, k)) {
    if (isPunctuator(tokens[k], '(') && k > start && isKeyword(tokens[k - 1], 'require')) {
      const specifier = stringLiteral(tokens, k + 1, tokens[k].close);
      const givesNames = isPunctuator(tokens[start], '{') && isPunctuator(tokens[k - 2], '=') && skipToken(tokens, k) === limit;
      return specifier === null ? null : { specifier, brace: givesNames ? start : -1 };
    }
  }
  return null;
}

/** Whether a statement starts at the token. A sign at the start of a line goes on with the statement before it. */
function startsStatement(token) {
  return token.atStatementStart && token.type !== TokenType.PUNCTUATOR && token.type !== TokenType.STRING;
}

/** The imports at the top level before the first test, in their order. */
function importsOf(tokens, firstTestCall) {
  const found = [];
  for (let k = 0; k < Math.min(tokens.length, firstTestCall); k++) {
    const statement = startsStatement(tokens[k]) ? importAt(tokens, k) : null;
    if (statement !== null) {
      found.push(...statement.modules);
      k = statement.end;
    } else if (tokens[k].close !== undefined) {
      k = tokens[k].close;
    }
  }
  return found;
}

/** The names that an import takes in braces, as the module calls them. */
function importedNames(tokens, statement) {
  if (statement.brace < 0) {
    return [];
  }
  return splitTopLevelArgs(tokens, statement.brace, skipBalanced(tokens, statement.brace))
    .filter((part) => part.start < part.end).map((part) => tokens[part.start].value);
}

/** Where new statements go: after the last import or the directives, or else before the first statement. */
function topOf(source, tokens, imports, lineBreak) {
  let last = imports.length > 0 ? imports[imports.length - 1].end : -1;
  if (last < 0) {
    for (let k = 0; k < tokens.length && tokens[k].type === TokenType.STRING && tokens[k].atStatementStart; k++) {
      k += Number(isPunctuator(tokens[k + 1], ';'));
      last = k;
    }
  }
  if (last < 0) {
    return { at: tokens[0].start, before: '', after: lineBreak };
  }
  const end = tokens[last].end;
  const restOfLine = /^[^\S\r\n]*(?:\/\/[^\r\n]*)?(?=[\r\n]|$)/.exec(source.slice(end));
  return restOfLine === null ? { at: end, before: lineBreak, after: lineBreak }
    : { at: end + restOfLine[0].length, before: lineBreak, after: '' };
}

/** How the names of the SDK that a file does not import yet come into it. */
function readSdkImport(tokens, imports, top, file, sdkFile) {
  const taken = imports.map((statement) => ({ ...statement, names: importedNames(tokens, statement) }))
    .find(({ names, specifier }) => names.includes(CASE_NAME) || names.includes(KIND_NAME)
      || /(?:^|\/)veridger-sdk(?:\.js)?$/.test(specifier));
  const names = taken === undefined ? [] : taken.names;
  const missing = {
    caseName: names.includes(CASE_NAME) ? null : CASE_NAME, kindName: names.includes(KIND_NAME) ? null : KIND_NAME, refusal: null
  };
  if (names.length > 0) {
    const parts = splitTopLevelArgs(tokens, taken.brace, skipBalanced(tokens, taken.brace)).filter((part) => part.start < part.end);
    return { ...missing, at: tokens[parts[parts.length - 1].end - 1].end, before: ', ', separator: ', ', after: '' };
  }
  const nowhere = { ...missing, at: 0, before: '', separator: '', after: '' };
  let specifier;
  if (taken !== undefined) {
    ({ specifier } = taken);
  } else if (sdkFile !== null) {
    const relative = path.relative(path.dirname(file), sdkFile).replace(/\\/g, '/');
    specifier = relative.startsWith('.') ? relative : `./${relative}`;
  } else {
    return { ...nowhere, refusal: 'the file does not import veridger-sdk.js: name that file with --js-sdk' };
  }
  const isModule = usesModules(tokens, imports, file);
  if (isModule === null) {
    return { ...nowhere, refusal: 'the file has no import, so whether it takes the SDK with import or with require is not known' };
  }
  const name = quoted(specifier);
  const [open, close] = isModule ? ['import { ', ` } from ${name};`] : ['const { ', ` } = require(${name});`];
  return { ...missing, at: top.at, before: `${top.before}${open}`, separator: ', ', after: `${close}${top.after}` };
}

/** The text as JavaScript writes it between single quotes. */
function quoted(text) {
  return `'${JSON.stringify(text).slice(1, -1).replaceAll("'", "\\'")}'`;
}

/** Whether the file is an ES module; null when nothing tells. */
function usesModules(tokens, imports, file) {
  if (imports.some((statement) => statement.isModule) || tokens.some((token) => token.atStatementStart && isKeyword(token, 'export'))) {
    return true;
  }
  if (imports.length > 0 || /\.cjs$/i.test(file)) {
    return false;
  }
  return /\.(?:mjs|[cm]?tsx?)$/i.test(file) ? true : null;
}

function readFile(file, projectRoot, sdkFile) {
  const source = readSource(file);
  const tokens = tokenize(source, file);
  const found = discoverInSource(source, file, { projectRoot });
  if (found.tests.length === 0) {
    return { path: found.file, imports: null, holders: [], tests: [], outerMarkers: [] };
  }
  const lineBreak = (/\r\n|\n|\r/.exec(source) || ['\n'])[0];
  const imports = importsOf(tokens, found.firstTestCall);
  const top = topOf(source, tokens, imports, lineBreak);
  const holder = {
    key: `${found.file}#${found.file}`,
    name: found.file,
    kind: found.kind || null,
    edits: [insertion(top.at, `${top.before}${top.before}${KIND_NAME}('$KIND');${top.after}${top.after}`)],
    refusal: found.kind === undefined ? 'its veridgerKind cannot be read' : null
  };
  const isOnlyOne = (entry) => found.tests.every((other) => other === entry || other.name !== entry.name);
  return {
    path: found.file,
    imports: readSdkImport(tokens, imports, top, file, sdkFile),
    holders: [holder],
    tests: found.tests.map((entry) => readTest(tokens, entry, holder, isOnlyOne(entry))),
    outerMarkers: found.markedSuites.map((suite) => readMarkedSuite(tokens, suite, found.file, found.tests))
  };
}

/** The options in the arguments, by name. */
function readOptions(argv) {
  const options = new Map();
  for (const arg of argv) {
    const [, name, value] = /^--(root|files0-from|out|sdk)=([^]*)$/.exec(arg) || [];
    if (name === undefined || options.has(name)) {
      throw new Error(`${name === undefined ? 'unknown argument' : 'an option given twice'}: ${JSON.stringify(arg)}`);
    }
    options.set(name, value);
  }
  for (const name of ['root', 'files0-from', 'out']) {
    if (!options.has(name)) {
      throw new Error(`--${name}=<path> is required`);
    }
  }
  return options;
}

/** The absolute path of a file that a person gave, which no link leads to. */
function givenFile(rawPath, label) {
  const file = manifest.validateSafePath(rawPath, label);
  manifest.rejectLinksAlongPath(file);
  // the entry itself, not what a link that appeared since would lead to; a missing file is said as one that is not there
  const entry = manifest.lstatOrNull(file);
  if (entry === null) {
    throw new Error(`${label} does not exist: ${JSON.stringify(rawPath)}`);
  }
  if (!entry.isFile()) {
    throw new Error(`${label} is not a file: ${JSON.stringify(rawPath)}`);
  }
  return file;
}

function run(argv) {
  const options = readOptions(argv);
  const projectRoot = manifest.validateProjectRoot(options.get('root'));
  const sdkFile = options.has('sdk') ? givenFile(options.get('sdk'), '--sdk path') : null;
  const files = readNulSeparatedList(options.get('files0-from')).map((given) => {
    const file = givenFile(given, 'source file path');
    if (!path.isAbsolute(given) && !manifest.isInsideFolder(projectRoot, file)) {
      throw new Error(`the source file path leaves the project root: ${given}`);
    }
    return file;
  });
  const sources = files.map((file) => readFile(file, projectRoot, sdkFile));
  manifest.writeTextAtomically(options.get('out'), JSON.stringify(sources));
}

if (require.main === module) {
  try {
    run(process.argv.slice(2));
  } catch (err) {
    process.stderr.write(`veridger-js-migrate: ${err.message}\n`);
    process.exitCode = 2;
  }
}
