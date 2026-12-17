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

// Run in a VS Code extension test host opened on the fixture from language-server.mjs.
const vscode = require('vscode');
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const log = data => fs.appendFileSync(process.env.BR_TEST_OUT, data + '\n');

// VS Code 1.151's executeDocumentRenameProvider result converter groups file moves ahead
// of all text edits. Inspect and apply the workbench's original order, as F2 does.
async function applyRename(document, position, newName) {
    const raw = await vscode.commands.executeCommand('_executeDocumentRenameProvider', document.uri,
        { lineNumber: position.line + 1, column: position.character + 1 }, newName);
    const ordered = new vscode.WorkspaceEdit();
    for (const edit of raw.edits) {
        if (edit.textEdit) {
            const { range, text } = edit.textEdit;
            ordered.replace(vscode.Uri.from(edit.resource), new vscode.Range(range.startLineNumber - 1,
                range.startColumn - 1, range.endLineNumber - 1, range.endColumn - 1), text);
        } else {
            ordered.renameFile(vscode.Uri.from(edit.oldResource), vscode.Uri.from(edit.newResource));
        }
    }
    return vscode.workspace.applyEdit(ordered);
}

exports.run = async () => {
    try {
        const fixture = path.relative(path.resolve(__dirname, '../target'), vscode.workspace.workspaceFolders[0].uri.fsPath);
        assert.match(fixture, /^ls-[a-zA-Z0-9_-]+[\\/]sample$/, 'Only run on a disposable test fixture');
        const open = async name => vscode.workspace.openTextDocument(
            vscode.Uri.joinPath(vscode.workspace.workspaceFolders[0].uri, 'src', 'sample', name + '.java'));
        const service = await open('Service');
        const user = await open('User');
        await vscode.window.showTextDocument(service);
        const java = await vscode.extensions.getExtension('redhat.java').activate();
        await vscode.extensions.getExtension('x2whisp.better-repositories').activate();
        log('Activated both extensions');
        await java.serverReady();
        log('Java is ready');
        const run = vscode.commands.executeCommand;
        const pos = service.positionAt(service.getText().indexOf('users.find') + 6);
        let items;
        for (let i = 0; i < 10; i++) {
            await sleep(900);
            const list = await run('vscode.executeCompletionItemProvider', service.uri, pos, '.');
            items = list.items.filter(item => item.label.label === 'findByEmailContaining');
            if (items.length) break;
        }
        log('Generated completions ' + JSON.stringify(items.map(i => i.label)));
        assert.equal(items.length, 2);
        assert.ok(items.every(item => /email contains the supplied text/.test(item.documentation)));
        const onName = pos.translate(0, 3);
        const hover = await run('vscode.executeHoverProvider', service.uri, onName);
        const markdown = hover.flatMap(h => h.contents).map(content => content.value).join('\n');
        log('Hover ' + markdown);
        assert.match(markdown, /sample\.User\.email/);
        assert.match(markdown.replaceAll('&nbsp;', ' '), /requested page of entities where email equals/);
        const definitions = await run('vscode.executeDefinitionProvider', service.uri, onName);
        log('Definitions ' + JSON.stringify(definitions));
        assert.match(JSON.stringify(definitions), /User.java/);
        for (const [name, rename, expected] of [['email', 'address', 'findByAddress'], ['User', 'Customer', 'CustomerRepository']]) {
            const position = user.positionAt(user.getText().indexOf(name === 'email' ? 'email;' : name) + 1);
            const edits = await run('vscode.executeDocumentRenameProvider', user.uri, position, rename);
            assert.ok(edits.entries().some(([, entries]) => entries.some(e => e.newText.includes(expected))));
            if (name === 'User') {
                assert.ok(await applyRename(user, position, rename));
                assert.match((await open('Customer')).getText(), /class Customer\b/);
                assert.match((await open('CustomerRepository')).getText(), /interface CustomerRepository extends UuidRepository<Customer>/);
                assert.match((await open('Accounts')).getText(), /interface Accounts .*Repository<Customer,java\.util\.UUID>/);
                assert.match(service.getText(), /CustomerRepository users/);
                assert.equal(fs.existsSync(user.uri.fsPath), false);
            }
            log('Rename ' + name + ' passed');
        }
        log('PASS');
    } catch (error) {
        log('FAIL ' + error.stack);
        throw error;
    }
};
