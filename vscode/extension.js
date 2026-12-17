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

'use strict';

const vscode = require('vscode');
const java = { language: 'java', scheme: 'file' };
const shortType = type => type.replace(/(?:[a-z_$][\w$]*\.)+/g, '');
const signature = method => method.name + '(' + method.types.map(shortType).join(', ') + ')';

function callSite(document, position) {
    const word = document.getWordRangeAtPosition(position, /[\p{L}_$][\p{L}\p{N}_$]*/u);
    const start = word?.start || position;
    const prefix = document.lineAt(start.line).text.slice(0, start.character);
    const match = /(\.|::)\s*$/.exec(prefix);
    if (!match) return;
    return {
        offset: document.offsetAt(new vscode.Position(start.line, match.index)),
        method: word ? document.getText(word) : '',
        reference: match[1] === '::',
        range: word || new vscode.Range(start, start)
    };
}

function snippet(method, reference) {
    const text = new vscode.SnippetString().appendText(method.name);
    if (!reference) {
        text.appendText('(');
        method.parameters.forEach((name, i) => {
            if (i) text.appendText(', ');
            text.appendPlaceholder(name);
        });
        text.appendText(')');
    }
    return text;
}

function activate(context) {
    const log = vscode.window.createOutputChannel('Better Repositories', { log: true });
    const inFlight = new Map();
    async function resolve(document, site, token) {
        if (!site || token?.isCancellationRequested) return;
        const key = JSON.stringify([document.uri.toString(), document.version, site.offset, site.method]);
        if (!inFlight.has(key)) {
            const request = vscode.commands.executeCommand('java.execute.workspaceCommand',
                'betterRepositories.resolve', document.uri.toString(), site.offset, site.method);
            inFlight.set(key, Promise.resolve(request).catch(error => {
                log.warn(String(error));
            }).finally(() => inFlight.delete(key)));
        }
        const result = await inFlight.get(key);
        if (!token?.isCancellationRequested && result?.methods?.length) return result;
    }
    context.subscriptions.push(log,
        vscode.languages.registerCompletionItemProvider(java, {
            async provideCompletionItems(document, position, token) {
                const site = callSite(document, position);
                const model = await resolve(document, site, token);
                if (!model) return;
                const hasArgs = /^\s*\(/.test(document.lineAt(position.line).text.slice(site.range.end.character));
                return model.methods.map(method => {
                    const item = new vscode.CompletionItem({
                        label: method.name,
                        detail: signature(method).slice(method.name.length),
                        description: shortType(method.result)
                    }, vscode.CompletionItemKind.Method);
                    item.detail = shortType(model.type) + ' · Better Repositories';
                    item.documentation = method.documentation;
                    item.range = site.range;
                    item.insertText = snippet(method, site.reference || hasArgs);
                    return item;
                });
            }
        }, '.', ':'),
        vscode.languages.registerHoverProvider(java, {
            async provideHover(document, position, token) {
                const site = callSite(document, position);
                if (!site?.method.match(/^(find|exists|delete)By/)) return;
                const model = await resolve(document, site, token);
                const methods = model?.methods.filter(m => m.name === site.method);
                if (!methods?.length) return;
                const text = new vscode.MarkdownString();
                for (const method of methods) {
                    text.appendCodeblock(shortType(method.result) + ' ' + signature(method), 'java');
                    text.appendText(method.documentation + '\n\n');
                }
                text.appendText('Generated from ' + methods[0].properties.map(p => p.owner + '.' + p.name).join(', '));
                return new vscode.Hover(text, site.range);
            }
        }),
        vscode.languages.registerDefinitionProvider(java, {
            async provideDefinition(document, position, token) {
                const site = callSite(document, position);
                if (!site?.method.match(/^(find|exists|delete)By/)) return;
                const model = await resolve(document, site, token);
                return model?.locations?.[site.method]?.map(({ uri, range: { start, end } }) =>
                    new vscode.Location(vscode.Uri.parse(uri),
                        new vscode.Range(start.line, start.character, end.line, end.character)));
            }
        }),
        vscode.commands.registerCommand('betterRepositories.showMethods', async () => {
            const editor = vscode.window.activeTextEditor;
            if (!editor) return;
            const document = editor.document;
            const version = document.version;
            const site = callSite(document, editor.selection.active);
            const model = await resolve(document, site);
            if (!model) {
                return vscode.window.showInformationMessage(
                    'Place the cursor after a repository variable and a dot, for example users. Check that the Java language server is in Standard mode.');
            }
            const choice = await vscode.window.showQuickPick(model.methods.map(method => ({
                label: signature(method), description: shortType(method.result), detail: method.documentation, method
            })), { title: model.type, placeHolder: 'Insert a generated repository method' });
            if (choice && version === document.version && editor === vscode.window.activeTextEditor) {
                const hasArgs = /^\s*\(/.test(document.lineAt(site.range.end.line).text.slice(site.range.end.character));
                await editor.insertSnippet(snippet(choice.method, site.reference || hasArgs), site.range);
            }
        })
    );
}

module.exports = { activate };
