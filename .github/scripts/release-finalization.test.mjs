import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = dirname(fileURLToPath(import.meta.url));
const script = join(dir, 'release-finalization.mjs');
const central = join(dir, 'check-central-release.sh');
const checkMain = join(dir, 'check-release-main.sh');
const pom = (version) => `<project>\n<groupId>io.vanslog</groupId>\n<artifactId>testcontainers-meilisearch</artifactId>\n<version>${version}</version>\n<properties><version>unchanged</version></properties>\n</project>\n`;
const readme = `testImplementation 'io.vanslog:testcontainers-meilisearch:2.0.0'\n<dependency><groupId>io.vanslog</groupId><artifactId>testcontainers-meilisearch</artifactId><version>2.0.0</version></dependency>\n<dependency><groupId>com.meilisearch.sdk</groupId><artifactId>meilisearch-java</artifactId><version>0.22.2</version></dependency>\n`;
function fixture(fn) {
  const root = mkdtempSync(join(tmpdir(), 'release-test-'));
  try { return fn(root); } finally { rmSync(root, { recursive: true, force: true }); }
}
function run(...args) { return spawnSync(process.execPath, [script, ...args], { encoding: 'utf8' }); }
function ok(result, output) { assert.equal(result.status, 0, result.stderr); assert.equal(result.stdout, output); }
function bad(result) { assert.notEqual(result.status, 0, result.stdout); }

test('prepare changes only project and install examples, then inspect and rewrite', () => fixture(root => {
  const p = join(root, 'pom.xml'), r = join(root, 'README.md');
  writeFileSync(p, pom('2.0.1-SNAPSHOT')); writeFileSync(r, readme);
  ok(run('prepare', p, r, '2.1.0'), 'version=2.1.0\ntag=v2.1.0\nnext_version=2.1.1-SNAPSHOT\n');
  assert.equal(readFileSync(p, 'utf8'), pom('2.1.0'));
  assert.equal(readFileSync(r, 'utf8'), readme.replaceAll('2.0.0', '2.1.0'));
  ok(run('inspect', p, 'Release 2.1.0.'), 'release=true\nversion=2.1.0\ntag=v2.1.0\nnext_version=2.1.1-SNAPSHOT\n');
  for (const subject of ['Release 2.1.0', 'Release 2.1.0. ', 'release 2.1.0.', 'Release 2.1.1.']) bad(run('inspect', p, subject));
  ok(run('rewrite', p), 'next_version=2.1.1-SNAPSHOT\n');
  assert.equal(readFileSync(p, 'utf8'), pom('2.1.1-SNAPSHOT'));
  assert.equal(readFileSync(r, 'utf8'), readme.replaceAll('2.0.0', '2.1.0'));
  ok(run('inspect', p, 'anything'), 'release=false\n');
}));

test('prepare rejects invalid versions, downgrades, wrong base lanes and ambiguous examples without mutation', () => fixture(root => {
  const p = join(root, 'pom.xml'), r = join(root, 'README.md');
  for (const [base, target] of [['2.1.0-SNAPSHOT', '2.0.9'], ['2.1.0', '2.1.0'], ['1.0.0-SNAPSHOT', '2.0.0'], ['2.0.0-SNAPSHOT', '1.9.9'], ...['2.01.0', '2.0.0-SNAPSHOT', 'v2.0.0', '2.0', '2.0.0\n'].map(v => ['2.0.0-SNAPSHOT', v])]) {
    writeFileSync(p, pom(base)); writeFileSync(r, readme);
    bad(run('prepare', p, r, target));
    assert.equal(readFileSync(p, 'utf8'), pom(base)); assert.equal(readFileSync(r, 'utf8'), readme);
  }
  writeFileSync(p, pom('2.0.0-SNAPSHOT')); writeFileSync(r, readme + readme);
  bad(run('prepare', p, r, '2.0.0')); assert.equal(readFileSync(p, 'utf8'), pom('2.0.0-SNAPSHOT'));
  const huge = '90071992547409931234567890';
  writeFileSync(p, pom(`2.0.${huge}-SNAPSHOT`)); writeFileSync(r, readme);
  ok(run('prepare', p, r, `2.0.${huge}`), `version=2.0.${huge}\ntag=v2.0.${huge}\nnext_version=2.0.90071992547409931234567891-SNAPSHOT\n`);
}));

test('snapshot and rewrite enforce branch and version lanes', () => fixture(root => {
  const p = join(root, 'pom.xml');
  for (const [version, branch, deploy] of [['2.0.1-SNAPSHOT', 'main', true], ['2.0.0', 'main', false], ['1.9.0-SNAPSHOT', '1.x', true], ['1.9.0', '1.x', false]]) {
    writeFileSync(p, pom(version)); ok(run('snapshot', p, branch), `deploy=${deploy}\nversion=${version}\n`);
  }
  for (const [version, branch] of [['1.0.0-SNAPSHOT', 'main'], ['2.0.0-SNAPSHOT', '1.x'], ['2.0.0-SNAPSHOT', 'feature'], ['2.0.00-SNAPSHOT', 'main']]) {
    writeFileSync(p, pom(version)); bad(run('snapshot', p, branch));
  }
  for (const version of ['1.0.0', '2.0.0-SNAPSHOT', '3.0.0']) { writeFileSync(p, pom(version)); bad(run('rewrite', p)); }
  for (const version of ['1.0.0', '3.0.0']) { writeFileSync(p, pom(version)); bad(run('inspect', p, 'Release 1.0.0.')); }
}));

test('main guard tolerates unrelated commits and only the exact snapshot finalization', () => fixture(root => {
  const path = join(root, 'pom.xml');
  function git(...args) {
    return execFileSync('git', ['-c', 'commit.gpgsign=false', '-c', 'user.name=Fixture',
      '-c', 'user.email=fixture@example.invalid', ...args], { cwd: root, encoding: 'utf8' }).trim();
  }
  function commit(subject, ...files) {
    git('add', ...files);
    git('commit', '-qm', subject);
    return git('rev-parse', 'HEAD');
  }
  const check = (release, main) => spawnSync('bash', [checkMain, release, main], { cwd: root, encoding: 'utf8' });

  git('init', '-q');
  writeFileSync(path, pom('2.1.0'));
  const release = commit('Release 2.1.0.', 'pom.xml');
  writeFileSync(join(root, 'unrelated'), 'keep');
  const later = commit('Unrelated change', 'unrelated');
  ok(check(release, later), 'release\n');
  bad(check(later, release));

  writeFileSync(path, pom('2.2.0-SNAPSHOT'));
  const wrongVersion = commit('Prepare next development iteration.', 'pom.xml');
  bad(check(release, wrongVersion));

  git('switch', '--detach', later);
  writeFileSync(path, pom('2.1.1-SNAPSHOT'));
  const wrongSubject = commit('Manual snapshot edit', 'pom.xml');
  bad(check(release, wrongSubject));

  git('switch', '--detach', later);
  writeFileSync(path, pom('2.1.1-SNAPSHOT'));
  const snapshot = commit('Prepare next development iteration.', 'pom.xml');
  ok(check(release, snapshot), 'snapshot\n');
  writeFileSync(join(root, 'unrelated'), 'still keep');
  ok(check(release, commit('Later unrelated change', 'unrelated')), 'snapshot\n');
}));

test('Central probe fails closed and verifies real JAR provenance', () => fixture(root => {
  const bin = join(root, 'bin'), meta = join(root, 'META-INF'), jar = join(root, 'fixture.jar');
  mkdirSync(bin); mkdirSync(meta);
  writeFileSync(join(bin, 'curl'), '#!/bin/sh\n[ "$CURL_EXIT" = 0 ] || exit "$CURL_EXIT"\nwhile [ "$#" -gt 0 ]; do if [ "$1" = --output ]; then shift; cp "$FIXTURE_JAR" "$1"; fi; shift; done\nprintf "%s" "$CURL_STATUS"\n', { mode: 0o755 });
  const sha = 'a'.repeat(40), wrong = 'b'.repeat(40);
  function archive(manifest) {
    rmSync(jar, { force: true });
    writeFileSync(join(meta, 'MANIFEST.MF'), manifest);
    execFileSync('zip', ['-q', jar, 'META-INF/MANIFEST.MF'], { cwd: root });
  }
  function probe(status, expected, exit = '0') {
    return spawnSync('bash', [central, '2.1.0', ...(expected === undefined ? [] : [expected])], { encoding: 'utf8', env: { ...process.env, PATH: `${bin}:${process.env.PATH}`, CURL_STATUS: status, CURL_EXIT: exit, FIXTURE_JAR: jar } });
  }
  archive(`Manifest-Version: 1.0\r\nRelease-Commit: ${sha}\r\n\r\n`);
  ok(probe('200', sha), 'deploy=false\n'); bad(probe('200', wrong)); bad(probe('200'));
  ok(probe('404'), 'deploy=true\n'); bad(probe('429', sha)); bad(probe('000', sha, '7'));
  archive('Manifest-Version: 1.0\r\n\r\n'); bad(probe('200', sha));
  archive(`Manifest-Version: 1.0\r\n\r\nName: entry\r\nRelease-Commit: ${sha}\r\n\r\n`); bad(probe('200', sha));
  archive(`Manifest-Version: 1.0\r\nRelease-Commit: ${sha.slice(0, 20)}\r\n ${sha.slice(20)}\r\n\r\n`); ok(probe('200', sha), 'deploy=false\n');
  archive(`Manifest-Version: 1.0\r\nRelease-Commit: ${sha}\r\nRelease-Commit: ${sha}\r\n\r\n`); bad(probe('200', sha));
}));
