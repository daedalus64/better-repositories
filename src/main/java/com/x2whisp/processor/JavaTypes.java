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

import com.sun.source.tree.Scope;
import com.sun.source.util.Trees;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.stream.Collectors;
import javax.lang.model.element.Element;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.IntersectionType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.TypeVariable;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Types;

final class JavaTypes {
    private JavaTypes() {}

    static DeclaredType declared(TypeMirror type) {
        while (type instanceof TypeVariable variable) {
            type = variable.getUpperBound();
        }
        if (type instanceof IntersectionType intersection) {
            return declared(intersection.getBounds().get(0));
        }
        return type instanceof DeclaredType declared ? declared : null;
    }

    static boolean accessible(Trees trees, Scope scope, TypeMirror type) {
        if (type instanceof DeclaredType declared) {
            return trees.isAccessible(scope, (TypeElement) declared.asElement())
                    && declared.getTypeArguments().stream().allMatch(t -> accessible(trees, scope, t));
        }
        if (type instanceof ArrayType array) {
            return accessible(trees, scope, array.getComponentType());
        }
        if (type instanceof WildcardType wildcard) {
            return accessible(trees, scope, wildcard.getExtendsBound())
                    && accessible(trees, scope, wildcard.getSuperBound());
        }
        return true;
    }

    // Keep the substituted types at every hop. A diamond can reach the same interface many times.
    static DeclaredType supertype(Types types, TypeMirror type, String name) {
        var pending = new ArrayDeque<TypeMirror>();
        var visited = new HashSet<Element>();
        pending.add(type);
        while (!pending.isEmpty()) {
            TypeMirror current = pending.removeFirst();
            if (current instanceof DeclaredType declared) {
                var element = (TypeElement) declared.asElement();
                if (!visited.add(element)) {
                    continue;
                }
                if (element.getQualifiedName().contentEquals(name)) {
                    return declared;
                }
            }
            pending.addAll(types.directSupertypes(current));
        }
        return null;
    }

    // TypeMirror.toString() can include type-use annotations in illegal source positions.
    static String source(TypeMirror type) {
        if (type instanceof DeclaredType declared) {
            TypeElement element = (TypeElement) declared.asElement();
            String name = declared.getEnclosingType() instanceof DeclaredType outer
                    ? source(outer) + "." + element.getSimpleName() : element.getQualifiedName().toString();
            var arguments = declared.getTypeArguments();
            return arguments.isEmpty() ? name : name + arguments.stream()
                    .map(JavaTypes::source).collect(Collectors.joining(", ", "<", ">"));
        }
        if (type instanceof ArrayType array) {
            return source(array.getComponentType()) + "[]";
        }
        if (type instanceof TypeVariable variable) {
            return variable.asElement().getSimpleName().toString();
        }
        if (type instanceof WildcardType wildcard) {
            if (wildcard.getExtendsBound() != null) {
                return "? extends " + source(wildcard.getExtendsBound());
            }
            return wildcard.getSuperBound() == null ? "?" : "? super " + source(wildcard.getSuperBound());
        }
        return type.getKind().name().toLowerCase(java.util.Locale.ROOT);
    }
}
