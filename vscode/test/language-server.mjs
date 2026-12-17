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

// Isolated end-to-end harness for the exact JDT LS distribution installed by Red Hat Java.
import { spawn } from 'node:child_process';
import { mkdirSync, mkdtempSync, readdirSync, writeFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { homedir } from 'node:os';
import { pathToFileURL } from 'node:url';
import assert from 'node:assert/strict';
import { setTimeout as sleep } from 'node:timers/promises';
process.chdir(join(import.meta.dirname, '..'));
const server = join(process.env.REDHAT_JAVA_HOME, 'server');
const launcher = readdirSync(join(server, 'plugins')).find(f => f.startsWith('org.eclipse.equinox.launcher_'));
const config = 'config_' + ({ win32: 'win', darwin: 'mac', linux: 'linux' })[process.platform];
const root = mkdtempSync(resolve('target/ls-'));
const workspace = join(root, 'sample');
const src = join(workspace, 'src', 'sample');
mkdirSync(src, { recursive: true });
const uri = name => pathToFileURL(join(src, name + '.java')).href;
const libs = ['org/springframework/data/spring-data-commons/4.2.0/spring-data-commons-4.2.0.jar',
    'org/springframework/data/spring-data-jpa/4.2.0/spring-data-jpa-4.2.0.jar',
    'jakarta/persistence/jakarta.persistence-api/3.2.0/jakarta.persistence-api-3.2.0.jar',
    'com/x2whisp/better-repositories/1.0.0-SNAPSHOT/better-repositories-1.0.0-SNAPSHOT.jar'];
writeFileSync(join(workspace, '.project'), `<projectDescription><name>sample</name>
  <buildSpec><buildCommand><name>org.eclipse.jdt.core.javabuilder</name></buildCommand></buildSpec>
  <natures><nature>org.eclipse.jdt.core.javanature</nature></natures></projectDescription>`);
writeFileSync(join(workspace, '.classpath'), `<classpath><classpathentry kind="src" path="src"/>
  <classpathentry kind="con" path="org.eclipse.jdt.launching.JRE_CONTAINER"/>
  ${libs.map(lib => `<classpathentry kind="lib" path="${join(homedir(), '.m2/repository', lib).replaceAll('\\', '/')}"/>`).join('')}
  <classpathentry kind="output" path="bin"/></classpath>`);
const files = {
    Audited: `package sample;
@jakarta.persistence.MappedSuperclass public abstract class Audited<K,V> {
    @jakarta.persistence.Id K id;
    V rank;
    String secret;
}`,
    Account: `package sample;
@jakarta.persistence.Entity public abstract class Account extends Audited<java.util.UUID,Integer> {
    String tenant;
}`,
    User: `package sample;
@jakarta.persistence.Entity public class User extends Account {
    String emailVerified;
    String email;
    @jakarta.persistence.ElementCollection java.util.Set<String> tags;
}`,
    Keyed: 'package sample;\npublic interface Keyed<K,T> extends org.springframework.data.jpa.repository.JpaRepository<T,K> {}',
    UuidRepository: 'package sample;\npublic interface UuidRepository<T> extends Keyed<java.util.UUID,T> {}',
    UserRepository: `package sample;
@com.x2whisp.BetterRepository(include = {"email", "emailVerified", "rank", "tenant", "tags"})
public interface UserRepository extends UuidRepository<User> {}`,
    Accounts: `package sample;
@com.x2whisp.BetterRepository(exclude = "secret")
public interface Accounts extends org.springframework.data.repository.Repository<User,java.util.UUID> { boolean existsByEmail(int id); }`,
    TakenRepository: 'package sample;\npublic interface TakenRepository {}',
    Service: `package sample;
class Service {
    UserRepository users;
    Accounts accounts;
    Service other;
    void findByEmail(String s) {}
    void run() {
        users.findByEmail("a");
        users.findByEmailVerified("b");
        users.findByRankGreaterThan(1);
        accounts.existsByTenant("north");
        accounts.existsByEmail("c");
        users.findByEmail(123);
        users.findByNonexistent("no");
        accounts.existsByEmail(123);
        java.util.function.Function<String,java.util.List<User>> finder = users::findByEmail;
        other.findByEmail("d");
        String s = "findByEmail";
    }
}`
};
for (const [name, text] of Object.entries(files)) writeFileSync(join(src, name + '.java'), text);
const bundle = resolve('target/better-repositories-jdt.jar');
const ls = spawn(join(process.env.JAVA_HOME, 'bin/java'), [
    '-Declipse.application=org.eclipse.jdt.ls.core.id1', '-Dosgi.bundles.defaultStartLevel=4',
    '-Declipse.product=org.eclipse.jdt.ls.core.product', '-Dosgi.checkConfiguration=true',
    '-Dosgi.sharedConfiguration.area=' + join(server, config), '-Dosgi.sharedConfiguration.area.readOnly=true',
    '-Dosgi.configuration.cascaded=true', '--add-modules=ALL-SYSTEM', '--add-opens', 'java.base/java.util=ALL-UNNAMED',
    '--add-opens', 'java.base/java.lang=ALL-UNNAMED', '-jar', join(server, 'plugins', launcher),
    '-data', join(root, 'data'), '-configuration', join(root, 'config')
], { cwd: root, windowsHide: true });
console.log(root);
ls.stderr.pipe(process.stderr);
const pending = new Map();
let sequence = 0, bytes = Buffer.alloc(0), ready = false;
function send(fields) {
    const message = JSON.stringify({ jsonrpc: '2.0', ...fields });
    ls.stdin.write('Content-Length: ' + Buffer.byteLength(message) + '\r\n\r\n' + message);
}
function request(method, params) {
    return new Promise((resolve, reject) => {
        const id = ++sequence;
        pending.set(id, response => response.error ? reject(Error(JSON.stringify(response.error))) : resolve(response.result));
        send({ id, method, params });
    });
}
ls.stdout.on('data', chunk => {
    bytes = Buffer.concat([bytes, chunk]);
    while (true) {
        const i = bytes.indexOf('\r\n\r\n');
        if (i < 0) return;
        const size = Number(/Content-Length: (\d+)/i.exec(bytes.subarray(0, i).toString())[1]);
        if (bytes.length < i + 4 + size) return;
        const msg = JSON.parse(bytes.subarray(i + 4, i + 4 + size));
        bytes = bytes.subarray(i + 4 + size);
        if (msg.method && msg.id != null) {
            send({ id: msg.id, result: msg.method === 'workspace/configuration' ? msg.params.items.map(() => null) : null });
        } else if (msg.method === 'language/status' && msg.params.type === 'ServiceReady') ready = true;
        else if (msg.method === 'window/logMessage' && msg.params.type === 1) console.error(msg.params.message);
        else if (pending.has(msg.id)) { pending.get(msg.id)(msg); pending.delete(msg.id); }
    }
});
function preview(edit) {
    const docs = new Map(Object.entries(files).map(([name, text]) => [uri(name), text]));
    for (const change of edit.documentChanges) {
        if (change.kind === 'rename') {
            assert.ok(docs.has(change.oldUri));
            assert.ok(!docs.has(change.newUri));
            docs.set(change.newUri, docs.get(change.oldUri));
            docs.delete(change.oldUri);
        } else {
            const key = change.textDocument.uri;
            let text = docs.get(key);
            assert.ok(text);
            const pos = ({ line, character }) => text.split('\n').slice(0, line)
                .reduce((n, l) => n + l.length + 1, character);
            for (const {range, newText} of change.edits.sort((a, b) => pos(b.range.start) - pos(a.range.start))) {
                text = text.slice(0, pos(range.start)) + newText + text.slice(pos(range.end));
            }
            docs.set(key, text);
        }
    }
    return name => docs.get(uri(name));
}
const timeout = setTimeout(() => { ls.kill(); throw Error('JDT LS timeout'); }, 75000);
try {
    const rootUri = pathToFileURL(workspace).href;
    const init = await request('initialize', {
        processId: process.pid, rootUri, workspaceFolders: [{ name: 'sample', uri: rootUri }],
        capabilities: { workspace: { workspaceEdit: { documentChanges: true, resourceOperations: ['create', 'rename', 'delete'] } } },
        initializationOptions: { bundles: [bundle], workspaceFolders: [rootUri], settings: { java: { autobuild: { enabled: false } } } }
    });
    console.log('Registered:', init.capabilities.executeCommandProvider?.commands?.filter(c => c.includes('betterRepositories')));
    send({ method: 'initialized', params: {} });
    for (let i = 0; i < 80 && !ready; i++) await sleep(250);
    for (const [name, text] of Object.entries(files)) send({ method: 'textDocument/didOpen', params: {
        textDocument: { uri: uri(name), text, version: 1, languageId: 'java' }
    } });
    await sleep(1200);
    const offset = files.Service.indexOf('.findByEmail');
    const result = await request('workspace/executeCommand', { command: 'betterRepositories.resolve',
        arguments: [uri('Service'), offset, 'findByEmail'] });
    console.log('Methods', result?.methods?.length, result?.locations);
    const rename = (line, word, newName, file = 'User') => request('textDocument/rename', {
        textDocument: { uri: uri(file) }, position: { line, character: files[file].split('\n')[line].indexOf(word) + 1 }, newName
    });
    const field = await rename(3, 'email', 'address');
    const type = await rename(1, 'User', 'Customer');
    assert.ok(result?.methods.some(m => m.name === 'findByEmailContaining'));
    assert.ok(result.methods.every(m => m.documentation?.length > 0));
    const docs = (name, firstType) => result.methods.find(m => m.name === name && m.types[0] === firstType).documentation;
    assert.match(docs('findByTagsContains', 'java.lang.String'), /tags contains the supplied element/);
    assert.match(docs('findByTagsContains', 'java.util.Collection<java.lang.String>'), /at least one/);
    assert.match(docs('deleteByTagsContains', 'java.util.Collection<java.lang.String>'), /each distinct input/);
    assert.ok(result.locations.findByEmail[0].uri.endsWith('/User.java'));
    const inherited = await request('workspace/executeCommand', { command: 'betterRepositories.resolve',
        arguments: [uri('Service'), files.Service.indexOf('.findByRank'), 'findByRankGreaterThan'] });
    assert.equal(inherited.entity, 'sample.User');
    assert.deepEqual(inherited.methods.find(m => m.name === 'findByRankGreaterThan').types, ['java.lang.Integer']);
    assert.ok(inherited.locations.findByRankGreaterThan[0].uri.endsWith('/Audited.java'));
    const byRank = preview(await rename(3, 'rank', 'score', 'Audited'));
    assert.equal(byRank('Service'), files.Service.replace('findByRankGreaterThan', 'findByScoreGreaterThan'));
    assert.equal(byRank('UserRepository'), files.UserRepository.replace('"rank"', '"score"'));
    const byTenant = preview(await rename(2, 'tenant', 'region', 'Account'));
    assert.equal(byTenant('Service'), files.Service.replace('existsByTenant', 'existsByRegion'));
    assert.equal(byTenant('UserRepository'), files.UserRepository.replace('"tenant"', '"region"'));
    const bySecret = preview(await rename(4, 'secret', 'token', 'Audited'));
    assert.equal(bySecret('Accounts'), files.Accounts.replace('"secret"', '"token"'));
    const byField = preview(field);
    assert.equal(byField('Service'), files.Service.replace('users.findByEmail(', 'users.findByAddress(')
        .replace('accounts.existsByEmail(', 'accounts.existsByAddress(')
        .replace('users::findByEmail', 'users::findByAddress'));
    assert.equal(byField('UserRepository'), files.UserRepository.replace('"email"', '"address"'));
    const byType = preview(type);
    assert.equal(byType('CustomerRepository'), files.UserRepository.replaceAll('User', 'Customer'));
    assert.equal(byType('Customer'), files.User.replaceAll('User', 'Customer'));
    assert.equal(byType('Accounts'), files.Accounts.replaceAll('User', 'Customer'));
    assert.equal(byType('Service'), files.Service.replaceAll('User', 'Customer'));
    await assert.rejects(rename(1, 'User', 'Taken'), /already exists/);
    const partial = files.Service.slice(0, offset + 1) + '\n    }\n}';
    send({ method: 'textDocument/didChange', params: {
        textDocument: { uri: uri('Service'), version: 2 }, contentChanges: [{text: partial}]
    } });
    const atDot = await request('workspace/executeCommand', { command: 'betterRepositories.resolve',
        arguments: [uri('Service'), offset, ''] });
    assert.ok(atDot?.methods.some(m => m.name === 'findByEmail'));
    console.log('Language server tests passed');
    await request('shutdown', null);
    send({ method: 'exit' });
} finally {
    clearTimeout(timeout);
    ls.kill();
}
