#!/usr/bin/env node
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const EXTENSIONS = new Map([
  ['.kt', 'kotlin'],
  ['.kts', 'kotlin'],
  ['.rs', 'rust'],
]);

function skipTemplate(source, start) {
  let depth = 1;
  let i = start + 2;
  while (i < source.length) {
    if (source.startsWith('"""', i)) {
      i = skipQuoted(source, i, '"""', true);
    } else if (source[i] === '"') {
      i = skipQuoted(source, i, '"', true);
    } else if (source[i] === '{') {
      depth += 1;
      i += 1;
    } else if (source[i] === '}') {
      depth -= 1;
      i += 1;
      if (depth === 0) return i;
    } else {
      i += 1;
    }
  }
  throw new Error(`unterminated string template starting at offset ${start}`);
}

function skipQuoted(source, start, quote, templates = false) {
  let i = start + quote.length;
  while (i < source.length) {
    if (quote === '"' && source[i] === '\\') {
      i += 2;
      continue;
    }
    if (templates && source.startsWith('${', i)) {
      i = skipTemplate(source, i);
      continue;
    }
    if (source.startsWith(quote, i)) {
      let end = i + quote.length;
      if (quote === '"""') {
        while (source[end] === '"') end += 1;
      }
      return end;
    }
    i += 1;
  }
  throw new Error(`unterminated string starting at offset ${start}`);
}

function skipRustRawString(source, start) {
  let i = start + 1;
  let hashes = 0;
  while (source[i] === '#') {
    hashes += 1;
    i += 1;
  }
  if (source[i] !== '"') return null;
  const closing = '"' + '#'.repeat(hashes);
  const end = source.indexOf(closing, i + 1);
  if (end === -1) throw new Error(`unterminated raw string starting at offset ${start}`);
  return end + closing.length;
}

function skipCharOrLifetime(source, start, language) {
  if (source[start + 1] === '\\') {
    const end = source.indexOf("'", start + 2);
    if (end === -1) throw new Error(`unterminated char literal at offset ${start}`);
    return end + 1;
  }
  const codePoint = source.codePointAt(start + 1);
  if (codePoint === undefined) return start + 1;
  const width = codePoint > 0xffff ? 2 : 1;
  if (source[start + 1 + width] === "'") return start + 2 + width;
  if (language === 'rust') return start + 1;
  throw new Error(`malformed char literal at offset ${start}`);
}

function blockCommentEnd(source, start) {
  let depth = 0;
  let i = start;
  while (i < source.length) {
    if (source.startsWith('/*', i)) {
      depth += 1;
      i += 2;
    } else if (source.startsWith('*/', i)) {
      depth -= 1;
      i += 2;
      if (depth === 0) return i;
    } else {
      i += 1;
    }
  }
  throw new Error(`unterminated block comment at offset ${start}`);
}

function isIdentChar(ch) {
  return ch !== undefined && /[\p{L}\p{N}_]/u.test(ch);
}

export function findComments(source, language) {
  const found = [];
  let i = 0;
  if (source.startsWith('#!') && !source.startsWith('#![')) {
    i = source.indexOf('\n');
    if (i === -1) return found;
  }
  while (i < source.length) {
    const ch = source[i];
    if (source.startsWith('//', i)) {
      const end = source.indexOf('\n', i);
      found.push(i);
      i = end === -1 ? source.length : end;
    } else if (source.startsWith('/*', i)) {
      found.push(i);
      i = blockCommentEnd(source, i);
    } else if (language === 'kotlin' && source.startsWith('"""', i)) {
      i = skipQuoted(source, i, '"""', true);
    } else if (ch === '"') {
      i = skipQuoted(source, i, '"', language === 'kotlin');
    } else if (language === 'rust' && (ch === 'r' || ch === 'b') && !isIdentChar(source[i - 1])) {
      const rawStart = ch === 'b' && source[i + 1] === 'r' ? i + 1 : i;
      const end = source[rawStart] === 'r' ? skipRustRawString(source, rawStart) : null;
      i = end ?? i + 1;
    } else if (ch === '\'') {
      i = skipCharOrLifetime(source, i, language);
    } else {
      i += 1;
    }
  }
  return found;
}

function lineOf(source, offset) {
  return source.slice(0, offset).split('\n').length;
}

function trackedFiles(root) {
  const out = execFileSync('git', ['ls-files', '-z'], { cwd: root, encoding: 'utf8' });
  return out.split('\0').filter((file) => file && EXTENSIONS.has(path.extname(file)));
}

function selfTest() {
  const cases = [
    ['kotlin', 'val url = "https://hub.example.invalid/x"', 0],
    ['kotlin', 'val t = """a // b /* c */"""', 0],
    ['kotlin', 'val c = \'/\'\nval d = \'\\\'\'', 0],
    ['kotlin', 'val s = "${"//"}"', 0],
    ['kotlin', 'val a = 1 // note', 1],
    ['kotlin', '/* a /* nested */ still */ val b = 2', 1],
    ['rust', 'fn f<\'a>(x: &\'a str) -> &\'a str { x }', 0],
    ['rust', 'let s = r#"// not a comment "quoted" "#;', 0],
    ['rust', 'let b = br"/* raw bytes */";', 0],
    ['rust', 'let c = \'"\'; let d = \'/\';', 0],
    ['rust', '/// doc', 1],
    ['rust', '//! inner doc', 1],
    ['rust', 'let x = 1; /* block */', 1],
    ['rust', '#![allow(dead_code)]\nfn main() {}', 0],
  ];
  for (const [language, source, expected] of cases) {
    const actual = findComments(source, language).length;
    if (actual !== expected) {
      throw new Error(`self-test failed for ${language}: ${JSON.stringify(source)} -> ${actual}`);
    }
  }
  console.log(`check-no-comments self-test passed (${cases.length} cases)`);
}

function main(argv) {
  if (argv.includes('--self-test')) {
    selfTest();
    return 0;
  }
  if (!argv.includes('--check')) {
    console.error('usage: node tools/check-no-comments.mjs --check | --self-test');
    return 2;
  }
  const root = execFileSync('git', ['rev-parse', '--show-toplevel'], { encoding: 'utf8' }).trim();
  const files = trackedFiles(root);
  const failures = [];
  for (const file of files) {
    const source = fs.readFileSync(path.join(root, file), 'utf8');
    const language = EXTENSIONS.get(path.extname(file));
    for (const offset of findComments(source, language)) {
      failures.push(`${file}:${lineOf(source, offset)}`);
    }
  }
  if (failures.length > 0) {
    console.error('Code comments are not allowed in .kt, .kts or .rs files:');
    for (const failure of failures) console.error(`  ${failure}`);
    return 1;
  }
  console.log(`No code comments in ${files.length} tracked .kt/.kts/.rs files`);
  return 0;
}

process.exitCode = main(process.argv.slice(2));
