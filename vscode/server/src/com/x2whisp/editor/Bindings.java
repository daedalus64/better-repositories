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

package com.x2whisp.editor;

import java.util.Map;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.WorkingCopyOwner;
import org.eclipse.jdt.core.dom.AST;
import org.eclipse.jdt.core.dom.ASTNode;
import org.eclipse.jdt.core.dom.ASTParser;
import org.eclipse.jdt.core.dom.CompilationUnit;
import org.eclipse.jdt.core.dom.Expression;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.NodeFinder;

final class Bindings {
    private Bindings() {}

    // Let JDT choose the actual overload, including handwritten overloads, without changing editor buffers.
    static CompilationUnit parse(ICompilationUnit unit, Map<String, String> overlays, IProgressMonitor monitor)
            throws JavaModelException {
        var parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setProject(unit.getJavaProject());
        parser.setUnitName(unit.getPath().toString());
        parser.setSource(unit.getSource().toCharArray());
        parser.setWorkingCopyOwner(new WorkingCopyOwner() {
            @Override public String findSource(String name, String packageName) {
                return overlays.get(packageName.isEmpty() ? name : packageName + "." + name);
            }
        });
        parser.setResolveBindings(true);
        parser.setBindingsRecovery(true);
        parser.setStatementsRecovery(true);
        return (CompilationUnit) parser.createAST(monitor);
    }

    static IType type(ITypeBinding binding) {
        if (binding == null || binding.isRecovered() || binding.isArray()) {
            return null;
        }
        return binding.getErasure().getJavaElement() instanceof IType type ? type : null;
    }

    static IType receiver(ICompilationUnit unit, int end, IProgressMonitor monitor)
            throws JavaModelException {
        String text = unit.getSource();
        if (end < 1 || end >= text.length()) {
            return null;
        }
        // Complete the unfinished expression in a private AST for requests immediately after a dot.
        var parser = ASTParser.newParser(AST.getJLSLatest());
        parser.setProject(unit.getJavaProject());
        parser.setUnitName(unit.getPath().toString());
        parser.setSource((text.substring(0, end) + ".toString()" + text.substring(end)
                .replaceFirst("^(?:\\.|::)\\w*(?:\\([^()]*\\))?", "")).toCharArray());
        parser.setResolveBindings(true);
        parser.setBindingsRecovery(true);
        parser.setStatementsRecovery(true);
        var root = parser.createAST(monitor);
        for (ASTNode node = NodeFinder.perform(root, end - 1, 1); node != null; node = node.getParent()) {
            if (node instanceof Expression expression && node.getStartPosition() + node.getLength() == end) {
                var type = type(expression.resolveTypeBinding());
                if (type != null) {
                    return type;
                }
            }
        }
        return null;
    }
}
