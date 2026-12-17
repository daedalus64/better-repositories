/*
 * Copyright 2026 Michael Feldmeier
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import { execFileSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, readdirSync, rmSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';

process.chdir(import.meta.dirname);
const extensions = process.env.VSCODE_EXTENSIONS || join(homedir(), '.vscode/extensions');
const java = process.env.REDHAT_JAVA_HOME || join(extensions, readdirSync(extensions)
    .filter(name => name.startsWith('redhat.java-'))
    .sort((a, b) => b.localeCompare(a, 'en', { numeric: true }))[0] || 'redhat.java');
const plugins = join(java, 'server/plugins');
if (!existsSync(plugins)) throw Error('Set REDHAT_JAVA_HOME to the installed redhat.java extension directory.');
const classes = 'target/classes';
rmSync(classes, { recursive: true, force: true });
mkdirSync(join(classes, 'META-INF'), { recursive: true });
for (const file of ['LICENSE', 'NOTICE']) {
    copyFileSync(join('..', file), file);
    copyFileSync(file, join(classes, 'META-INF', file));
}
const sources = ['server/src', '../src/main/java/com/x2whisp/processor'].flatMap(dir =>
    readdirSync(dir, { recursive: true }).filter(file => file.endsWith('.java')).map(file => join(dir, file)));
const run = (tool, args) => execFileSync(process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', tool) : tool,
    args, { stdio: 'inherit', windowsHide: true });
run('javac', ['--release', '25', '-encoding', 'UTF-8', '-proc:none', '-classpath', join(plugins, '*'),
    '-d', classes, '../src/main/java/com/x2whisp/BetterRepository.java', ...sources]);
run('jar', ['--create', '--file', 'target/better-repositories-jdt.jar', '--manifest', 'server/MANIFEST.MF',
    '-C', 'server', 'plugin.xml', '-C', classes, '.']);
