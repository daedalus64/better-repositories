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

package com.x2whisp.maven;

import com.x2whisp.processor.RepositorySources;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import javax.inject.Named;
import javax.inject.Singleton;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticListener;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.codehaus.plexus.compiler.CompilerConfiguration;
import org.codehaus.plexus.compiler.CompilerException;
import org.codehaus.plexus.compiler.CompilerMessage;
import org.codehaus.plexus.compiler.CompilerResult;
import org.codehaus.plexus.compiler.javac.JavacCompiler;

/**
 * Compiles repositories annotated with {@link com.x2whisp.BetterRepository @BetterRepository}
 * so that callers can use generated query methods in the same build.
 * The original Java files stay unchanged.
 *
 * <h2>Maven setup</h2>
 * <p>Run Maven on a full JDK 25 or newer. Add {@code com.x2whisp:better-repositories}
 * to the application's dependencies with {@code provided} scope to expose the annotation.
 * Add the same version to the Maven Compiler Plugin to load this compiler.
 *
 * <pre>{@code
 * <plugin>
 *     <groupId>org.apache.maven.plugins</groupId>
 *     <artifactId>maven-compiler-plugin</artifactId>
 *     <version>3.16.0</version>
 *     <configuration>
 *         <compilerId>better-repositories</compilerId>
 *     </configuration>
 *     <dependencies>
 *         <dependency>
 *             <groupId>com.x2whisp</groupId>
 *             <artifactId>better-repositories</artifactId>
 *             <version>1.0.0-SNAPSHOT</version>
 *         </dependency>
 *     </dependencies>
 * </plugin>
 * }</pre>
 *
 * <h2>Compilation</h2>
 * <ol>
 *   <li><strong>Analyze.</strong> Resolve the entity, persistent properties and existing
 *       repository methods. Plan the missing methods without writing class files.</li>
 *   <li><strong>Compile.</strong> Pass the updated source to {@code javac} along with the
 *       application's configured processors, such as Lombok.</li>
 * </ol>
 * <p>Entity mappings must be available during analysis. Setting {@code proc} to
 * {@code none} disables generation. Forked builds use temporary copies of changed files.
 *
 * @author Michael Feldmeier
 * @see com.x2whisp.BetterRepository
 */
@Named("better-repositories")
@Singleton
public final class BetterRepositoriesCompiler extends JavacCompiler {
    /** Creates the compiler instance that Maven selects by {@link #getCompilerId() compiler ID}. */
    public BetterRepositoriesCompiler() {}

    /**
     * Identifies this compiler to the Maven Compiler Plugin.
     *
     * @return {@code better-repositories}, the value of the plugin's {@code compilerId} setting
     */
    @Override
    public String getCompilerId() {
        return "better-repositories";
    }

    /**
     * Compiles the selected source files using Maven's language level, classpath and module path.
     * If processing is disabled or no source needs analysis, the standard compiler handles the build.
     *
     * @param config source files, output directory and compiler options supplied by Maven
     * @return the build status and diagnostics from analysis and compilation
     * @throws CompilerException if the compiler is unavailable, the inputs cannot be prepared
     *         or the compiler cannot run
     */
    @Override
    public CompilerResult performCompile(CompilerConfiguration config) throws CompilerException {
        if ("none".equals(config.getProc())) {
            return super.performCompile(config);
        }
        var compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new CompilerException("Better Repositories requires Maven to run on a full JDK 25 or newer.");
        }
        var charset = config.getSourceEncoding() == null
                ? Charset.defaultCharset() : Charset.forName(config.getSourceEncoding());
        var messages = new ArrayList<CompilerMessage>();
        DiagnosticListener<JavaFileObject> diagnostics = d -> messages.add(message(d));
        try (var files = compiler.getStandardFileManager(diagnostics, null, charset)) {
            var sources = files.getJavaFileObjects(getSourceFiles(config));
            if (!hasRepositories(sources)) {
                return super.performCompile(config);
            }
            Files.createDirectories(Path.of(config.getOutputLocation()));
            // Ask Plexus for the same language level, module path and classpath as the real build.
            var options = List.of(buildCompilerArguments(config, new String[0], Runtime.version().toString()));
            var edits = new RepositorySources();
            if (!edits.analyze(compiler, files, diagnostics, options, sources)) {
                return new CompilerResult(false, messages);
            }
            if (config.isFork()) {
                var result = compileForked(config, sources, edits, charset);
                result.getCompilerMessages().addAll(messages);
                return result;
            }
            var units = new ArrayList<JavaFileObject>();
            for (var source : sources) {
                units.add(edits.apply(source));
            }
            boolean success = compiler.getTask(null, files, diagnostics, options, null, units).call();
            return new CompilerResult(success, messages);
        } catch (IOException | IllegalArgumentException e) {
            throw new CompilerException("Cannot compile repositories: " + e.getMessage(), e);
        }
    }

    /**
     * Checks whether a source might contain the annotation. Unicode escapes require
     * a full compiler pass because they can spell part of the annotation name.
     *
     * @param sources compilation units selected by Maven
     * @return whether to run repository analysis
     * @throws IOException if a source cannot be read
     */
    private static boolean hasRepositories(Iterable<? extends JavaFileObject> sources) throws IOException {
        for (var source : sources) {
            String text = source.getCharContent(false).toString();
            if (text.contains("BetterRepository") || text.contains("\\u")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Supplies a forked compiler with file paths for the updated sources. Only changed files
     * need temporary copies. The original source list is restored even if compilation fails.
     *
     * @param config Maven configuration for the forked compiler
     * @param sources original compilation units
     * @param edits repository methods planned during analysis
     * @param charset source encoding used to write the temporary files
     * @return the forked compiler's result
     * @throws IOException if a source cannot be read or a temporary file cannot be written or removed
     * @throws CompilerException if the forked compiler cannot run
     */
    private CompilerResult compileForked(CompilerConfiguration config, Iterable<? extends JavaFileObject> sources,
                                         RepositorySources edits, Charset charset) throws IOException, CompilerException {
        var original = config.getSourceFiles();
        var inputs = new LinkedHashSet<File>();
        var temporary = new ArrayList<Path>();
        try {
            for (var source : sources) {
                var unit = edits.apply(source);
                Path path = Path.of(source.toUri());
                if (source != unit) {
                    Path directory = Files.createTempDirectory("better-repositories-");
                    temporary.add(directory);
                    path = directory.resolve(path.getFileName());
                    temporary.add(path);
                    Files.writeString(path, unit.getCharContent(false), charset);
                }
                inputs.add(path.toFile());
            }
            config.setSourceFiles(inputs);
            return super.performCompile(config);
        } finally {
            config.setSourceFiles(original);
            for (var path : temporary.reversed()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /**
     * Converts a Java diagnostic into a Maven compiler message.
     *
     * @param diagnostic warning, error or other message from the Java compiler
     * @return the localized message with its severity and source position, using zero for unknown coordinates
     */
    private static CompilerMessage message(Diagnostic<? extends JavaFileObject> diagnostic) {
        var source = diagnostic.getSource();
        int line = (int) Math.max(0, diagnostic.getLineNumber());
        int column = (int) Math.max(0, diagnostic.getColumnNumber());
        return new CompilerMessage(source == null ? null : source.getName(),
                CompilerMessage.Kind.valueOf(diagnostic.getKind().name()), line, column, line, column,
                diagnostic.getMessage(Locale.getDefault()));
    }
}
