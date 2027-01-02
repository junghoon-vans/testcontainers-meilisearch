#!/usr/bin/env node
import { readFileSync, writeFileSync } from 'node:fs';

const stablePattern = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/;
const versionPattern = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(-SNAPSHOT)?$/;
const projectPattern = /(<groupId>io\.vanslog<\/groupId>\s*<artifactId>testcontainers-meilisearch<\/artifactId>\s*<version>)([^<]+)(<\/version>)/g;

function fail(message) { throw new Error(message); }
function parseVersion(value, stable = false) {
  const match = (stable ? stablePattern : versionPattern).exec(value);
  if (!match) fail(`Invalid ${stable ? 'stable ' : ''}version: ${value}`);
  return { parts: match.slice(1, 4).map(BigInt), snapshot: Boolean(match[4]) };
}
function readPom(path) {
  const text = readFileSync(path, 'utf8');
  const matches = [...text.matchAll(projectPattern)];
  if (matches.length !== 1) fail('Expected exactly one project version for io.vanslog:testcontainers-meilisearch');
  const version = matches[0][2];
  return { text, version, ...parseVersion(version) };
}
function replacePom(text, version) {
  return text.replace(projectPattern, (_, before, old, after) => before + version + after);
}
function compare(a, b) {
  for (let i = 0; i < 3; i++) {
    if (a[i] < b[i]) return -1;
    if (a[i] > b[i]) return 1;
  }
  return 0;
}
function next(parts) { return `${parts[0]}.${parts[1]}.${parts[2] + 1n}-SNAPSHOT`; }
function output(values) { for (const [key, value] of Object.entries(values)) console.log(`${key}=${value}`); }
function v2Stable(pom) {
  if (pom.parts[0] !== 2n || pom.snapshot) fail('Expected a stable v2 project version');
}
function rewriteReadme(text, version) {
  const gradle = /(testImplementation\s+['"]io\.vanslog:testcontainers-meilisearch:)([^'"\r\n]+)(['"])/g;
  const maven = /(<groupId>io\.vanslog<\/groupId>\s*<artifactId>testcontainers-meilisearch<\/artifactId>\s*<version>)([^<]+)(<\/version>)/g;
  for (const [name, pattern] of [['Gradle', gradle], ['Maven', maven]]) {
    if ([...text.matchAll(pattern)].length !== 1) fail(`Expected exactly one ${name} install example`);
  }
  return text.replace(gradle, (_, a, old, b) => a + version + b)
    .replace(maven, (_, a, old, b) => a + version + b);
}

try {
  const [command, ...args] = process.argv.slice(2);
  if (command === 'prepare' && args.length === 3) {
    const [pomPath, readmePath, version] = args;
    const pom = readPom(pomPath);
    const target = parseVersion(version, true);
    if (pom.parts[0] !== 2n || !pom.snapshot || target.parts[0] !== 2n || compare(target.parts, pom.parts) < 0) {
      fail('Release must be v2 and not older than the current v2 snapshot');
    }
    const readme = rewriteReadme(readFileSync(readmePath, 'utf8'), version);
    writeFileSync(pomPath, replacePom(pom.text, version));
    writeFileSync(readmePath, readme);
    output({ version, tag: `v${version}`, next_version: next(target.parts) });
  } else if (command === 'inspect' && args.length === 2) {
    const [pomPath, subject] = args;
    const pom = readPom(pomPath);
    if (pom.parts[0] !== 2n) fail('Expected a v2 project version');
    if (pom.snapshot) output({ release: 'false' });
    else {
      v2Stable(pom);
      if (subject !== `Release ${pom.version}.`) fail('Release commit subject does not match project version');
      output({ release: 'true', version: pom.version, tag: `v${pom.version}`, next_version: next(pom.parts) });
    }
  } else if (command === 'snapshot' && args.length === 2) {
    const [pomPath, branch] = args;
    const pom = readPom(pomPath);
    const major = branch === 'main' ? 2n : branch === '1.x' ? 1n : null;
    if (major === null || pom.parts[0] !== major) fail('Project version does not match snapshot branch');
    output({ deploy: String(pom.snapshot), version: pom.version });
  } else if (command === 'rewrite' && args.length === 1) {
    const pom = readPom(args[0]);
    v2Stable(pom);
    const version = next(pom.parts);
    writeFileSync(args[0], replacePom(pom.text, version));
    output({ next_version: version });
  } else fail('Usage: prepare POM README VERSION | inspect POM SUBJECT | snapshot POM BRANCH | rewrite POM');
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}
