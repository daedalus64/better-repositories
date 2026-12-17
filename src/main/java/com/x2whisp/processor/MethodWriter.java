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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Types;

/** Renders methods and reserves signatures, including those inherited with type substitutions. */
final class MethodWriter {
    record Parameter(String type, String erased, String name) {
        Parameter(String type, String name) {
            this(type, type, name);
        }
    }

    // Keep the meaning with the predicate. A property name can itself end in a query keyword.
    record Query(String suffix, String condition) {
        Query named(String name) {
            return new Query(name, condition);
        }

        String find(boolean unique) {
            return unique ? "Returns the entity where " + condition + ", or an empty Optional if none matches."
                    : "Returns all entities where " + condition + ".";
        }

        String page() {
            return "Returns the requested page of entities where " + condition + ".";
        }

        String exists() {
            return "Returns true if there is an entity where " + condition + ".";
        }

        String delete() {
            return "Deletes entities where " + condition + ". Returns the number deleted. Run in a write transaction.";
        }
    }

    private record Signature(String name, List<String> erased) {}

    static final Parameter PAGEABLE = new Parameter("org.springframework.data.domain.Pageable", "pageable");
    private final Map<Signature, String> returns = new HashMap<>();
    private final StringBuilder output = new StringBuilder();
    private final Types types;
    private final String implementation;
    private final String list;
    private final String page;
    private final String optional;
    private final List<RepositoryModel.Method> signatures;
    private List<RepositoryModel.Property> origins = List.of();

    MethodWriter(ProcessingEnvironment env, TypeElement repository, TypeMirror domain, boolean collect) {
        signatures = collect ? new ArrayList<>() : null;
        types = env.getTypeUtils();
        implementation = repository.getKind() == ElementKind.INTERFACE ? "default " : "";
        String argument = "<" + JavaTypes.source(domain) + ">";
        list = "java.util.List" + argument;
        page = "org.springframework.data.domain.Page" + argument;
        optional = "java.util.Optional" + argument;
        for (var method : ElementFilter.methodsIn(env.getElementUtils().getAllMembers(repository))) {
            var resolved = (ExecutableType) types.asMemberOf((DeclaredType) repository.asType(), method);
            List<String> parameters = resolved.getParameterTypes().stream()
                    .map(t -> JavaTypes.source(types.erasure(t))).toList();
            returns.put(new Signature(method.getSimpleName().toString(), parameters),
                    JavaTypes.source(resolved.getReturnType()));
        }
    }

    void origins(List<JpaModel.Property> properties) {
        if (signatures != null) {
            origins = properties.stream().map(RepositoryModel.Property::of).toList();
        }
    }

    List<RepositoryModel.Method> signatures() {
        return List.copyOf(signatures);
    }

    Parameter parameter(TypeMirror type, String name) {
        return new Parameter(JavaTypes.source(type), JavaTypes.source(types.erasure(type)), name);
    }

    void finder(Query query, Parameter parameter, boolean unique) {
        finder(query, parameter, unique, "");
    }

    void finder(Query query, Parameter parameter, boolean unique, String annotations) {
        method(annotations, unique ? optional : list, "findBy" + query.suffix(),
                List.of(parameter), null, query.find(unique));
        if (!unique) {
            method(annotations, page, "findBy" + query.suffix(), List.of(parameter, PAGEABLE), null, query.page());
        }
    }

    void unique(Query query, String predicate, List<Parameter> parameters) {
        method("", optional, "findBy" + predicate, parameters, null, query.find(true));
        method("", "boolean", "existsBy" + predicate, parameters, null, query.exists());
        if (!predicate.equals(query.suffix())) {
            String arguments = parameters.stream().map(Parameter::name).collect(Collectors.joining(", "));
            delegate(optional, "findBy" + query.suffix(), parameters,
                    "findBy" + predicate, parameters, arguments, query.find(true));
            delegate("boolean", "existsBy" + query.suffix(), parameters,
                    "existsBy" + predicate, parameters, arguments, query.exists());
        }
    }

    void exists(Query query, Parameter parameter, String annotations) {
        method(annotations, "boolean", "existsBy" + query.suffix(), List.of(parameter), null, query.exists());
    }

    void existsAndDelete(Query query, Parameter parameter) {
        exists(query, parameter, "");
        method("", "long", "deleteBy" + query.suffix(), List.of(parameter), null, query.delete());
    }

    void alias(Query query, String target, Parameter parameter, boolean unique, boolean includeDelete) {
        delegateFinder(query, parameter, unique, target, parameter, parameter.name());
        delegate("boolean", "existsBy" + query.suffix(), List.of(parameter),
                "existsBy" + target, List.of(parameter), parameter.name(), query.exists());
        if (includeDelete) {
            delegate("long", "deleteBy" + query.suffix(), List.of(parameter),
                    "deleteBy" + target, List.of(parameter), parameter.name(), query.delete());
        }
    }

    void delegateFinder(Query query, Parameter parameter, boolean unique, String target,
                        Parameter targetParameter, String argument) {
        delegate(unique ? optional : list, "findBy" + query.suffix(), List.of(parameter),
                "findBy" + target, List.of(targetParameter), argument, query.find(unique));
        if (!unique) {
            delegate(page, "findBy" + query.suffix(), List.of(parameter, PAGEABLE),
                    "findBy" + target, List.of(targetParameter, PAGEABLE), argument + ", pageable", query.page());
        }
    }

    private void delegate(String result, String name, List<Parameter> parameters, String target,
                          List<Parameter> targetParameters, String arguments, String documentation) {
        // A handwritten projection can have the same arguments but a different result.
        if (result.equals(returns.get(signature(target, targetParameters)))) {
            method("", result, name, parameters, "return " + target + "(" + arguments + ");",
                    documentation + " Delegates to " + target + ".");
        }
    }

    void deleteContainingAny(Query query, Parameter values, Parameter element) {
        String name = "deleteBy" + query.suffix();
        if ("long".equals(returns.get(signature(name, List.of(element))))) {
            // A bulk DELETE with a subquery on the same association can lose its matches
            // when Hibernate cleans the join table first. Use Spring Data's entity deletes.
            method("", "long", name, List.of(values),
                    "long count = 0L; for (var item : new java.util.LinkedHashSet<>(values)) { "
                            + "count += " + name + "(item); } return count;",
                    query.delete() + " Processes each distinct input once.");
        }
    }

    private void method(String annotations, String result, String name, List<Parameter> parameters, String body,
                        String documentation) {
        if (returns.putIfAbsent(signature(name, parameters), result) != null) {
            return;
        }
        if (signatures != null) {
            signatures.add(new RepositoryModel.Method(name, result, parameters.stream().map(Parameter::type).toList(),
                    parameters.stream().map(Parameter::erased).toList(),
                    parameters.stream().map(Parameter::name).toList(), origins, documentation));
        }
        String arguments = parameters.stream().map(p -> p.type() + " " + p.name()).collect(Collectors.joining(", "));
        output.append("/** ").append(documentation).append(" */ ")
                .append(annotations).append("public ").append(body == null ? "abstract " : implementation)
                .append(result).append(' ').append(name).append('(').append(arguments).append(')')
                .append(body == null ? ";" : " { " + body + " }").append('\n');
    }

    private Signature signature(String name, List<Parameter> parameters) {
        return new Signature(name, parameters.stream().map(Parameter::erased).toList());
    }

    String source() {
        return output.toString();
    }
}
