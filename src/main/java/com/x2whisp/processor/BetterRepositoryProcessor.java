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

import com.x2whisp.BetterRepository;
import com.sun.source.util.Trees;
import java.util.List;
import java.util.Set;
import javax.annotation.processing.AbstractProcessor;
import javax.annotation.processing.RoundEnvironment;
import javax.annotation.processing.SupportedAnnotationTypes;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;

@SupportedAnnotationTypes("com.x2whisp.BetterRepository")
final class BetterRepositoryProcessor extends AbstractProcessor {
    private final RepositorySources sources;

    BetterRepositoryProcessor(RepositorySources sources) {
        this.sources = sources;
    }

    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.latestSupported();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        for (Element element : round.getElementsAnnotatedWith(BetterRepository.class)) {
            if (element.getKind() != ElementKind.INTERFACE && !(element.getKind() == ElementKind.CLASS
                    && element.getModifiers().contains(Modifier.ABSTRACT))) {
                error(element, "Query methods require a repository interface or abstract class.");
                continue;
            }
            TypeElement repository = (TypeElement) element;
            BetterRepository options = repository.getAnnotation(BetterRepository.class);
            TypeMirror domain = resolve(repository);
            if (domain == null) {
                continue;
            }
            DeclaredType entity = JavaTypes.declared(domain);
            if (entity == null || !Jpa.domain(entity.asElement())) {
                error(repository, "Expected an @Entity or @MappedSuperclass, found " + domain + ".");
                continue;
            }
            if (processingEnv.getElementUtils().getTypeElement("org.springframework.data.domain.Page") == null
                    || processingEnv.getElementUtils().getTypeElement("org.springframework.data.domain.Pageable") == null) {
                error(repository, "Spring Data Page and Pageable must be on the compile classpath.");
                continue;
            }
            var planner = new QueryPlanner(processingEnv, repository, domain, sources.observer);
            String methods = planner.plan(entity, Set.copyOf(List.of(options.include())),
                    Set.copyOf(List.of(options.exclude())));
            if (!methods.isEmpty()) {
                var trees = Trees.instance(processingEnv);
                var path = trees.getPath(repository);
                var unit = path.getCompilationUnit();
                long end = trees.getSourcePositions().getEndPosition(unit, path.getLeaf());
                if (end <= 0) {
                    error(repository, "Cannot locate the repository declaration in its source file.");
                } else {
                    sources.append(unit.getSourceFile().toUri(), Math.toIntExact(end), methods);
                }
            }
        }
        return true;
    }

    private TypeMirror resolve(TypeElement repository) {
        var types = processingEnv.getTypeUtils();
        DeclaredType base = JavaTypes.supertype(types, repository.asType(),
                "org.springframework.data.repository.Repository");
        TypeMirror inferred = base == null || base.getTypeArguments().isEmpty()
                ? null : base.getTypeArguments().get(0);
        // Class-valued annotation members may be sources being compiled in this very round.
        for (var annotation : repository.getAnnotationMirrors()) {
            String key = switch (annotation.getAnnotationType().toString()) {
                case "com.x2whisp.BetterRepository" -> "value";
                case "org.springframework.data.repository.RepositoryDefinition" -> "domainClass";
                default -> null;
            };
            if (key == null || !(Jpa.value(annotation, key) instanceof TypeMirror explicit)
                    || explicit.getKind() == TypeKind.VOID) {
                continue;
            }
            if (inferred != null && !types.isSameType(types.erasure(inferred), types.erasure(explicit))) {
                error(repository, "Explicit entity " + explicit + " conflicts with repository domain " + inferred + ".");
                return null;
            }
            if (inferred == null) {
                inferred = explicit;
            }
        }
        if (inferred == null) {
            error(repository, "Cannot infer the entity. Extend Repository<Entity, ID> or use @BetterRepository(Entity.class).");
        }
        return inferred;
    }

    private void error(Element element, String message) {
        processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, "@BetterRepository: " + message, element);
    }
}
