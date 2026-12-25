#!/usr/bin/env node
// The checks a working tree needs (ADR-0012 §3). A check is a function of the files it reads, so it is named by them:
// its fingerprint is the hash of what git holds at each of its inputs. A check whose fingerprint is that of
// origin/main, which the merge queue checked in full, or that of a run that passed on this Mac, in any worktree, has
// nothing new to say and does not run.
//
//   steps.mjs plan            print the checks to run, one per line: <task> <unit> <fingerprint> <KEY=value or ->
//   steps.mjs pass <fp>...    record that the checks of these fingerprints passed
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const KEEP_DAYS = 30;

// The pinned tools that build and test: another version can give another result. The scripts that run the checks are
// not here: their own tests and shellcheck check them (the unit harness), and the merge queue runs every check with
// them, so a change of a script does not run the checks of the apps again.
const TOOLS = ['.tool-versions', '.xcode-version'];
// What a check that talks to the local my reads besides its own files: the commit of my is under shared/.
const SERVER = ['scripts/my.sh', 'shared'];
const API_DOCUMENT = ['shared/api/openapi.yaml', 'scripts/check/api-scope.mjs'];

function git(cwd, args, env) {
  return execFileSync('git', args, { cwd, encoding: 'utf8', env: { ...process.env, ...env }, stdio: ['ignore', 'pipe', 'pipe'] }).trim();
}

function read(file) {
  try { return fs.readFileSync(file, 'utf8'); } catch { return ''; }
}

// Every name that `own` reaches through `direct`, itself included.
function closure(own, direct) {
  const seen = new Set();
  const visit = (name) => {
    if (seen.has(name)) return;
    seen.add(name);
    for (const next of direct(name)) visit(next);
  };
  visit(own);
  return [...seen];
}

// The packages of app/ios/Packages, each with the local packages its Package.swift names and its test targets.
function iosPackages(root) {
  const dir = path.join(root, 'app/ios/Packages');
  const packages = new Map();
  for (const name of fs.existsSync(dir) ? fs.readdirSync(dir).sort() : []) {
    const manifest = read(path.join(dir, name, 'Package.swift'));
    if (!manifest) continue;
    packages.set(name, {
      needs: [...manifest.matchAll(/\.package\(\s*path:\s*"\.\.\/([^"]+)"/g)].map(m => m[1]),
      tests: [...manifest.matchAll(/\.testTarget\(\s*name:\s*"([^"]+)"/g)].map(m => m[1]),
    });
  }
  return packages;
}

// The directories of the Gradle module (":core:data") and of every module its build file reaches with project(":…").
function androidModules(root, module) {
  const dirOf = name => 'app/and/' + name.split(':').filter(Boolean).join('/');
  return closure(module, name =>
    [...read(path.join(root, dirOf(name), 'build.gradle.kts')).matchAll(/project\(\s*"(:[^"]+)"\s*\)/g)].map(m => m[1]),
  ).map(dirOf);
}

// Every unit of checking: the task that runs it, the files it reads, and the variable that names it to a task that
// runs several. `always` marks one that reads what git does not hold (the installed tools) or every file (Markdown).
export function units(root, platform = process.platform) {
  const list = [
    { name: 'toolchain', task: 'toolchain:check', always: true },
    { name: 'docs', task: 'docs:check', always: true },
    { name: 'harness', task: 'harness:check', inputs: ['scripts', 'tools', 'site', 'testers', '.claude', 'tasks', 'Taskfile.yml', '.tool-versions'] },
    { name: 'kotlin-client', task: 'android:api-check', inputs: [...TOOLS, ...API_DOCUMENT, 'app/and/core/api/src/generated'] },
    { name: 'android', task: 'android:verify', inputs: [...TOOLS, 'app/and', 'shared', '.editorconfig'] },
    { name: 'relay', task: 'relay:check', inputs: [...TOOLS, 'relay'] },
    { name: 'relay-test', task: 'relay:test', inputs: [...TOOLS, ...SERVER, 'relay'] },
  ];
  const build = ['app/and/build-logic', 'app/and/gradle', 'app/and/build.gradle.kts', 'app/and/settings.gradle.kts', 'app/and/gradle.properties'];
  for (const module of [':core:api', ':core:data']) {
    list.push({
      name: `android-integration${module.replaceAll(':', '-')}`, task: 'android:verify', set: ['ANDROID_INTEGRATION', module],
      inputs: [...TOOLS, ...SERVER, ...build, ...androidModules(root, module)],
    });
  }
  if (platform !== 'darwin') return list; // the merge queue checks iOS on macOS
  const packages = iosPackages(root);
  const sources = name => closure(name, each => packages.get(each)?.needs ?? []).map(each => `app/ios/Packages/${each}`);
  list.push(
    { name: 'swift-client', task: 'ios:api-check', inputs: [...TOOLS, ...API_DOCUMENT, 'app/ios/Tools/APIGenerator',
      'app/ios/Packages/API/Sources/GeneratedAPI', 'app/ios/Packages/API/openapi-generator-config.yaml'] },
    { name: 'ios-static', task: 'ios:static', inputs: [...TOOLS, 'app/ios', '.swift-format', 'scripts/check/ios-layout.pl'] },
    { name: 'ios-app', task: 'ios:build', inputs: [...TOOLS, 'app/ios'] },
    { name: 'ios-integration-keychain', task: 'ios:test', after: true, set: ['IOS_TEST_LAYERS', 'integration-keychain'],
      inputs: [...TOOLS, ...SERVER, 'app/ios'] },
  );
  for (const [name, { tests }] of packages) {
    list.push({ name: `ios-package-${name}`, task: 'ios:packages', set: ['IOS_PACKAGES', name], inputs: [...TOOLS, ...sources(name)] });
    for (const layer of new Set(tests.map(target => (target.endsWith('IntegrationTests') ? 'integration' : 'unit')))) {
      list.push({ name: `ios-${layer}-${name}`, task: 'ios:test', after: true, set: ['IOS_TEST_LAYERS', `${layer}-${name}`],
        inputs: [...TOOLS, ...(layer === 'integration' ? SERVER : ['shared']), ...sources(name)] });
    }
  }
  return list;
}

// The tree of the working directory as it is now, committed or not, without what .gitignore names.
export function workingTree(root) {
  const index = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'kit-index-')), 'index');
  try {
    const own = git(root, ['rev-parse', '--path-format=absolute', '--git-path', 'index']);
    if (fs.existsSync(own)) fs.copyFileSync(own, index); // keeps what git knows of each file, so only changed ones are read
    git(root, ['add', '--all'], { GIT_INDEX_FILE: index });
    return git(root, ['write-tree'], { GIT_INDEX_FILE: index });
  } finally {
    fs.rmSync(path.dirname(index), { recursive: true, force: true });
  }
}

// What `tree` holds at the inputs of the unit, as one hash. An input that is absent counts as absent.
export function fingerprint(root, unit, tree) {
  const inputs = [...new Set(unit.inputs)].sort();
  const held = git(root, ['ls-tree', tree, '--', ...inputs]);
  return createHash('sha256').update(`${unit.name}\n${held}\n`).digest('hex');
}

function store(root) {
  return path.join(git(root, ['rev-parse', '--path-format=absolute', '--git-common-dir']), 'kit-passed');
}

// The units that have to run, each with its fingerprint and why.
export function plan(root, platform = process.platform) {
  const base = git(root, ['merge-base', 'origin/main', 'HEAD']);
  const tree = workingTree(root);
  const passed = store(root);
  const needed = [];
  const settled = [];
  for (const unit of units(root, platform)) {
    if (unit.always) { needed.push({ ...unit, fingerprint: '-' }); continue; }
    const now = fingerprint(root, unit, tree);
    if (now === fingerprint(root, unit, base)) settled.push(unit.name);
    else if (fs.existsSync(path.join(passed, now))) settled.push(unit.name);
    else needed.push({ ...unit, fingerprint: now });
  }
  return { needed, settled };
}

function pass(root, fingerprints) {
  const dir = store(root);
  fs.mkdirSync(dir, { recursive: true });
  const old = Date.now() - KEEP_DAYS * 24 * 3600 * 1000;
  for (const name of fs.readdirSync(dir)) {
    if (fs.statSync(path.join(dir, name)).mtimeMs < old) fs.rmSync(path.join(dir, name), { force: true });
  }
  for (const each of fingerprints) {
    if (/^[0-9a-f]{64}$/.test(each)) fs.writeFileSync(path.join(dir, each), '');
  }
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const root = git(process.cwd(), ['rev-parse', '--show-toplevel']);
  const [command, ...rest] = process.argv.slice(2);
  if (command === 'plan') {
    const { needed, settled } = plan(root);
    if (settled.length > 0) {
      process.stderr.write(`kit: nothing new to check in ${settled.join(', ')}: the files they read are those of origin/main or of a run that passed\n`);
    }
    for (const unit of needed) {
      process.stdout.write(`${unit.task} ${unit.name} ${unit.fingerprint} ${unit.set ? unit.set.join('=') : '-'} ${unit.after ? 'after' : 'first'}\n`);
    }
  } else if (command === 'pass') {
    pass(root, rest);
  } else {
    process.stderr.write('usage: steps.mjs plan | steps.mjs pass <fingerprint>...\n');
    process.exit(2);
  }
}
