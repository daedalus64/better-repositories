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

package com.x2whisp.processor;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.tools.DiagnosticListener;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;

/** Plans edits in a processing-only task. The real compilation receives the same files and URIs. */
public final class RepositorySources {
    private static final Pattern ESCAPED_BRACE = Pattern.compile("\\\\u+007[dD]$");
    private final Map<URI, NavigableMap<Integer, String>> edits = new HashMap<>();
    final Consumer<RepositoryModel> observer;

    public RepositorySources() {
        this(null);
    }

    /** Supply an observer to receive resolved signatures and their originating properties. */
    public RepositorySources(Consumer<RepositoryModel> observer) {
        this.observer = observer;
    }

    void append(URI file, int end, String methods) {
        edits.computeIfAbsent(file, _ -> new TreeMap<>()).put(end, methods);
    }

    public boolean analyze(JavaCompiler compiler, JavaFileManager files,
                           DiagnosticListener<JavaFileObject> diagnostics, List<String> options,
                           Iterable<? extends JavaFileObject> sources) {
        // Other processors and compiler plugins must run only once, on the enriched source.
        var analysis = new ArrayList<String>();
        for (var it = options.iterator(); it.hasNext();) {
            String option = it.next();
            if (option.equals("-processor")) {
                it.next();
            } else if (!option.startsWith("-proc:") && !option.startsWith("-Xplugin:")
                    && !option.startsWith("-A") && !option.startsWith("-implicit:")) {
                analysis.add(option);
            }
        }
        analysis.addAll(List.of("-proc:only", "-implicit:none", "-Xlint:-processing"));
        var task = compiler.getTask(null, files, diagnostics, analysis, null, sources);
        task.setProcessors(List.of(new BetterRepositoryProcessor(this)));
        return task.call();
    }

    public JavaFileObject apply(JavaFileObject original) throws IOException {
        var changes = edits.get(original.toUri());
        if (changes == null) {
            return original;
        }
        var text = new StringBuilder(original.getCharContent(false));
        // Work backwards so nested and sibling declarations keep their original offsets.
        for (var change : changes.descendingMap().entrySet()) {
            int end = change.getKey();
            int brace = end - 1;
            if (end > text.length()) {
                throw new IOException("Repository source changed during compilation: " + original.getName());
            }
            if (text.charAt(brace) != '}') {
                // SourcePositions reports raw offsets, including Java Unicode escape sequences.
                var escape = ESCAPED_BRACE.matcher(text).region(0, end);
                if (!escape.find()) {
                    throw new IOException("Cannot locate repository closing brace in " + original.getName());
                }
                brace = escape.start();
            }
            // Preserve line numbers for diagnostics and debugging in the original file.
            text.insert(brace, " " + change.getValue().replace('\n', ' '));
        }
        return SimpleJavaFileObject.forSource(original.toUri(), text.toString());
    }
}
