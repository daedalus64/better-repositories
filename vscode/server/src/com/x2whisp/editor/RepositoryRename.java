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

import com.x2whisp.processor.RepositoryModel;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IField;
import org.eclipse.jdt.core.IMember;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaModelException;
import org.eclipse.jdt.core.dom.*;
import org.eclipse.jdt.core.refactoring.CompilationUnitChange;
import org.eclipse.jdt.ls.core.internal.corext.refactoring.rename.RenameSupport;
import org.eclipse.ltk.core.refactoring.*;
import org.eclipse.ltk.core.refactoring.participants.CheckConditionsContext;
import org.eclipse.ltk.core.refactoring.participants.RenameParticipant;
import org.eclipse.text.edits.MultiTextEdit;
import org.eclipse.text.edits.ReplaceEdit;

/** Adds related edits to the Java language server's normal rename transaction. */
public final class RepositoryRename extends RenameParticipant {
    private IMember target;
    private ProjectModel project;
    private final List<Refactoring> renames = new ArrayList<>();

    @Override public String getName() {
        return "Better Repositories";
    }

    @Override protected boolean initialize(Object element) {
        if (!(element instanceof IType || element instanceof IField)) {
            return false;
        }
        target = (IMember) element;
        IType owner = target instanceof IType type ? type : target.getDeclaringType();
        try {
            return owner != null && !owner.isBinary()
                    && (ProjectModel.annotated(owner, "Entity") || ProjectModel.annotated(owner, "MappedSuperclass")
                    || ProjectModel.annotated(owner, "Embeddable"))
                    && owner.getJavaProject().findType("com.x2whisp.BetterRepository") != null;
        } catch (JavaModelException e) {
            return false;
        }
    }

    @Override
    public RefactoringStatus checkConditions(IProgressMonitor monitor, CheckConditionsContext context) {
        try {
            return check(monitor);
        } catch (CoreException e) {
            return RefactoringStatus.createFatalErrorStatus(e.getMessage());
        }
    }

    private RefactoringStatus check(IProgressMonitor monitor) throws CoreException {
        var status = new RefactoringStatus();
        renames.clear();
        if (!getArguments().getUpdateReferences()) {
            return status;
        }
        try {
            project = ProjectModel.read(target.getJavaProject(), null, monitor);
        } catch (IOException e) {
            return RefactoringStatus.createFatalErrorStatus("Could not read repository sources: " + e.getMessage());
        }
        if (target instanceof IType entity) {
            for (var entry : project.entries()) {
                var repo = entry.type();
                if (!entry.model().entity().equals(entity.getFullyQualifiedName('.'))
                        || !repo.getElementName().equals(entity.getElementName() + "Repository")) {
                    continue;
                }
                String newName = getArguments().getNewName() + "Repository";
                if (repo.getDeclaringType() == null && repo.getPackageFragment()
                        .getCompilationUnit(newName + ".java").exists()) {
                    return RefactoringStatus.createFatalErrorStatus(newName + ".java already exists.");
                }
                // JDT LS splits the type edit and resource rename for the LSP client.
                var rename = RenameSupport.create(repo, newName, RenameSupport.UPDATE_REFERENCES)
                        .getRenameRefactoring();
                var checks = rename.checkAllConditions(monitor);
                if (checks.hasError()) {
                    return RefactoringStatus.createFatalErrorStatus(checks.getMessageMatchingSeverity(checks.getSeverity()));
                }
                renames.add(rename);
            }
        }
        return status;
    }

    @Override public Change createChange(IProgressMonitor monitor) throws CoreException {
        var change = new CompositeChange(getName());
        for (var rename : renames) {
            var child = rename.createChange(monitor);
            mergeOverlappingChanges(child);
            change.add(child);
        }
        if (target instanceof IField field && project != null) {
            addCalls(field, change, monitor);
        }
        return change.getChildren().length == 0 ? null : change;
    }

    // Both refactorings usually touch the repository file. LTK discards a participant's
    // second change to an already modified file unless we contribute to the existing one.
    private void mergeOverlappingChanges(Change change) {
        if (!(change instanceof CompositeChange group)) {
            return;
        }
        for (var child : group.getChildren()) {
            if (child instanceof TextChange text) {
                var existing = getTextChange(text.getModifiedElement());
                if (existing != null && existing != text) {
                    for (var edit : text.getEdit().getChildren()) {
                        existing.addEdit(edit.copy());
                    }
                    group.remove(child);
                }
            } else {
                mergeOverlappingChanges(child);
            }
        }
    }

    private record Call(String owner, String name, List<String> parameters) {}

    private void addCalls(IField field, CompositeChange changes, IProgressMonitor monitor) throws CoreException {
        var methods = new HashMap<Call, String>();
        String owner = field.getDeclaringType().getFullyQualifiedName('.');
        String oldName = field.getElementName();
        String replacement = getArguments().getNewName();
        var filters = new java.util.HashSet<String>();
        for (var entry : project.entries()) {
            var model = entry.model();
            // Excluded properties have no generated method, but their declaring class is still known.
            if (model.properties().stream().anyMatch(p -> p.owner().equals(owner) && p.member().equals(oldName))) {
                filters.add(model.type());
            }
            for (var method : model.methods()) {
                String updated = renamed(method, owner, oldName, replacement);
                if (updated != null) {
                    methods.put(new Call(model.type(), method.name(), method.erased()), updated);
                }
            }
        }
        for (var unit : project.units()) {
            ProjectModel.check(monitor);
            String text = unit.getSource();
            if (!(text.contains(capitalize(oldName)) || text.contains("\"" + oldName + "\""))) {
                continue;
            }
            var edits = new ArrayList<ReplaceEdit>();
            var ast = Bindings.parse(unit, project.overlays(), monitor);
            ast.accept(new ASTVisitor() {
                @Override public boolean visit(SimpleName name) {
                    if (!(name.getParent() instanceof MethodInvocation || name.getParent() instanceof MethodReference)
                            || !(name.resolveBinding() instanceof IMethodBinding binding) || binding.isRecovered()) {
                        return true;
                    }
                    var method = binding.getMethodDeclaration();
                    var params = Arrays.stream(method.getParameterTypes())
                            .map(type -> type.getErasure().getQualifiedName()).toList();
                    String updated = methods.get(new Call(method.getDeclaringClass().getQualifiedName(),
                            name.getIdentifier(), params));
                    if (updated != null && Arrays.stream(ast.getProblems()).noneMatch(error -> error.isError()
                            && error.getSourceStart() <= name.getStartPosition()
                            && error.getSourceEnd() >= name.getStartPosition())) {
                        edits.add(new ReplaceEdit(name.getStartPosition(), name.getLength(), updated));
                    }
                    return true;
                }

                @Override public boolean visit(NormalAnnotation annotation) {
                    var binding = annotation.resolveTypeBinding();
                    var type = enclosing(annotation);
                    if (binding != null && binding.getQualifiedName().equals("com.x2whisp.BetterRepository")
                            && type != null && filters.contains(type.getQualifiedName())) {
                        for (var pair : annotation.values()) {
                            var member = (MemberValuePair) pair;
                            if (List.of("include", "exclude").contains(member.getName().getIdentifier())) {
                                member.getValue().accept(new ASTVisitor() {
                                    @Override public boolean visit(StringLiteral literal) {
                                        if (literal.getLiteralValue().equals(oldName)) {
                                            edits.add(new ReplaceEdit(literal.getStartPosition(), literal.getLength(),
                                                    "\"" + replacement + "\""));
                                        }
                                        return false;
                                    }
                                });
                            }
                        }
                    }
                    return true;
                }
            });
            merge(unit, changes, edits);
        }
    }

    private static ITypeBinding enclosing(ASTNode node) {
        for (; node != null; node = node.getParent()) {
            if (node instanceof AbstractTypeDeclaration type) {
                return type.resolveBinding();
            }
        }
        return null;
    }

    private void merge(ICompilationUnit unit, CompositeChange changes, List<ReplaceEdit> edits) {
        if (edits.isEmpty()) {
            return;
        }
        TextChange change = getTextChange(unit);
        if (change == null) {
            change = new CompilationUnitChange(getName(), unit);
            change.setEdit(new MultiTextEdit());
            changes.add(change);
        }
        for (var edit : edits) {
            change.addEdit(edit);
        }
    }

    private static String renamed(RepositoryModel.Method method, String owner, String oldName, String newName) {
        int cursor = method.name().indexOf("By") + 2;
        for (var part : method.properties()) {
            String token = capitalize(part.name());
            int offset = method.name().indexOf(token, cursor);
            if (offset < 0) {
                return null;
            }
            cursor = offset + token.length();
            if (part.owner().equals(owner) && part.member().equals(oldName)) {
                return method.name().substring(0, offset) + capitalize(newName) + method.name().substring(cursor);
            }
        }
        return null;
    }

    private static String capitalize(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }
}
