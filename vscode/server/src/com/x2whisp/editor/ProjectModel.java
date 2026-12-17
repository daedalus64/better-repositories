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
import com.x2whisp.processor.RepositorySources;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import org.eclipse.core.resources.ResourcesPlugin;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.jdt.core.IClasspathEntry;
import org.eclipse.jdt.core.ICompilationUnit;
import org.eclipse.jdt.core.IJavaProject;
import org.eclipse.jdt.core.IPackageFragment;
import org.eclipse.jdt.core.IPackageFragmentRoot;
import org.eclipse.jdt.core.IType;
import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.JavaModelException;

/** Snapshot of one imported Java project. Only our own processor runs in the language server. */
final class ProjectModel {
    private final Map<String, IType> repositories = new LinkedHashMap<>();
    private final Map<String, RepositoryModel> models = new LinkedHashMap<>();
    private final Map<String, String> enriched = new LinkedHashMap<>();
    private final List<ICompilationUnit> units = new ArrayList<>();

    record Entry(IType type, RepositoryModel model) {}

    List<Entry> entries() {
        return models.values().stream().filter(m -> repositories.containsKey(m.type()))
                .map(m -> new Entry(repositories.get(m.type()), m)).toList();
    }

    List<ICompilationUnit> units() {
        return units;
    }

    Map<String, String> overlays() {
        return enriched;
    }

    static void check(IProgressMonitor monitor) {
        if (monitor != null && monitor.isCanceled()) {
            throw new OperationCanceledException();
        }
    }

    static boolean annotated(IType type, String annotation) throws JavaModelException {
        for (var candidate : type.getAnnotations()) {
            String name = candidate.getElementName();
            if (name.equals(annotation) || name.endsWith("." + annotation)) {
                return true;
            }
        }
        return false;
    }

    static ProjectModel read(IJavaProject project, IType only, IProgressMonitor monitor)
            throws CoreException, IOException {
        var index = new ProjectModel();
        var roots = new LinkedHashSet<Path>();
        var inputs = new LinkedHashSet<ICompilationUnit>();
        if (only != null) {
            inputs.add(only.getCompilationUnit());
        }
        for (var root : project.getPackageFragmentRoots()) {
            if (root.getKind() != IPackageFragmentRoot.K_SOURCE) {
                continue;
            }
            addPath(roots, root.getPath());
            if (only == null) {
                for (var child : root.getChildren()) {
                    if (!(child instanceof IPackageFragment pkg)) {
                        continue;
                    }
                    for (var unit : pkg.getCompilationUnits()) {
                        check(monitor);
                        index.units.add(unit);
                        if (unit.getSource().contains("BetterRepository")) {
                            inputs.add(unit);
                        }
                    }
                }
            }
        }
        if (inputs.isEmpty()) {
            return index;
        }
        // Include unsaved mappings from the editor, without analyzing unrelated open files.
        for (var unit : JavaCore.getWorkingCopies(null)) {
            if (unit.getJavaProject().equals(project) && unit.hasUnsavedChanges()
                    && unit.getSource().contains("persistence")) {
                inputs.add(unit);
            }
        }
        var sources = new LinkedHashMap<ICompilationUnit, JavaFileObject>();
        for (var unit : inputs) {
            for (var type : unit.getAllTypes()) {
                if (annotated(type, "BetterRepository")) {
                    index.repositories.put(type.getFullyQualifiedName('.'), type);
                }
            }
            sources.put(unit, SimpleJavaFileObject.forSource(unit.getResource().getLocationURI(), unit.getSource()));
        }
        if (index.repositories.isEmpty()) {
            return index;
        }
        var paths = new LinkedHashSet<Path>();
        addPath(paths, project.getOutputLocation());
        for (var entry : project.getResolvedClasspath(true)) {
            switch (entry.getEntryKind()) {
                case IClasspathEntry.CPE_LIBRARY -> addPath(paths, entry.getPath());
                case IClasspathEntry.CPE_PROJECT -> {
                    var dependency = project.getJavaModel().getJavaProject(entry.getPath().lastSegment());
                    if (dependency.exists()) {
                        addPath(paths, dependency.getOutputLocation());
                    }
                }
                case IClasspathEntry.CPE_SOURCE -> addPath(paths, entry.getOutputLocation());
                default -> { }
            }
        }
        check(monitor);
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var files = compiler.getStandardFileManager(_ -> {}, null, null)) {
            files.setLocationFromPaths(StandardLocation.CLASS_PATH, paths);
            files.setLocationFromPaths(StandardLocation.SOURCE_PATH, roots);
            // Unfinished method bodies are common during editing. Only publish resolved models.
            var planner = new RepositorySources(model -> index.models.put(model.type(), model));
            planner.analyze(compiler, files, _ -> {}, List.of("-Xprefer:source"), sources.values());
            if (only == null) {
                for (var entry : sources.entrySet()) {
                    var original = entry.getValue();
                    var overlay = planner.apply(original);
                    if (overlay != original) {
                        String content = overlay.getCharContent(false).toString();
                        for (var type : entry.getKey().getTypes()) {
                            index.enriched.put(type.getFullyQualifiedName('.'), content);
                        }
                    }
                }
            }
        }
        return index;
    }

    private static void addPath(LinkedHashSet<Path> paths, IPath path) {
        if (path == null) {
            return;
        }
        var resource = path.getDevice() == null
                ? ResourcesPlugin.getWorkspace().getRoot().findMember(path) : null;
        var location = resource == null ? path : resource.getLocation();
        if (location != null && Files.exists(location.toPath()) && !location.lastSegment().equals("jrt-fs.jar")) {
            paths.add(location.toPath());
        }
    }
}
