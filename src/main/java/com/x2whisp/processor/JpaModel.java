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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.util.Types;

/** Persistent members in the context of a particular, possibly parameterized, entity. */
final class JpaModel {
    record Property(String name, TypeMirror type, Element member, boolean propertyAccess, AnnotationMirror mapping) {
        String column() {
            return Jpa.value(mapping, "name") instanceof String value && !value.isBlank() ? value : name;
        }

        boolean embedded() {
            return Jpa.has(member, "Embedded") || Jpa.has(member, "EmbeddedId")
                    || (type instanceof DeclaredType declared && Jpa.has(declared.asElement(), "Embeddable"));
        }

        // Implementing a persistent getter does not redeclare its identifier or column mapping.
        Property inherit(Property parent) {
            if (member.getKind() == ElementKind.METHOD && parent.member.getKind() == ElementKind.METHOD
                    && !Jpa.mapped(member) && Jpa.mapped(parent.member)) {
                return new Property(name, type, parent.member, parent.propertyAccess, parent.mapping);
            }
            return this;
        }
    }

    final Map<String, Property> properties = new LinkedHashMap<>();
    final Set<String> unique = new HashSet<>();
    final List<List<Property>> compound = new ArrayList<>();

    JpaModel(Types types, DeclaredType root, boolean inheritedAccess) {
        var hierarchy = hierarchy((TypeElement) root.asElement());
        boolean defaultAccess = Jpa.has(root.asElement(), "Embeddable")
                ? inheritedAccess : defaultAccess(hierarchy, inheritedAccess);
        var overrides = new HashMap<String, AnnotationMirror>();
        for (TypeElement owner : hierarchy) {
            readMembers(types, root, owner, propertyAccess(owner, defaultAccess), overrides);
            collectOverrides(owner, overrides);
        }
        properties.values().removeIf(p -> p.member().getModifiers().contains(Modifier.TRANSIENT)
                || Jpa.has(p.member(), "Transient"));
        for (Property property : properties.values()) {
            if (Boolean.TRUE.equals(Jpa.value(property.mapping(), "unique"))
                    || Jpa.has(property.member(), "OneToOne")) {
                unique.add(property.name());
            }
        }
        for (TypeElement owner : hierarchy) {
            for (Object constraint : Jpa.values(Jpa.annotation(owner, "Table"), "uniqueConstraints")) {
                addConstraint((AnnotationMirror) constraint);
            }
        }
    }

    private void readMembers(Types types, DeclaredType root, TypeElement owner, boolean getters,
                             Map<String, AnnotationMirror> overrides) {
        Map<String, Property> local = new LinkedHashMap<>();
        for (Element member : owner.getEnclosedElements()) {
            if (member.getModifiers().contains(Modifier.STATIC)) {
                continue;
            }
            String name;
            TypeMirror type;
            // Resolve every inherited member against the fully bound leaf, even across unmapped classes.
            if (propertyAccess(member, getters)) {
                if (!(member instanceof ExecutableElement method) || (name = getter(method)) == null) {
                    continue;
                }
                type = ((ExecutableType) types.asMemberOf(root, method)).getReturnType();
            } else if (member.getKind() == ElementKind.FIELD) {
                name = member.getSimpleName().toString();
                type = types.asMemberOf(root, member);
            } else {
                continue;
            }
            var column = overrides.get(name);
            if (column == null) {
                column = Jpa.annotation(member, "Column");
            }
            if (column == null) {
                column = Jpa.annotation(member, "JoinColumn");
            }
            var property = new Property(name, type, member, getters, column);
            if (Jpa.has(member, "Access")) {
                local.put(name, property);
            } else {
                local.putIfAbsent(name, property);
            }
        }
        local.forEach((name, property) -> properties.merge(name, property, Property::inherit));
    }

    // Apply each override only to ancestors. The most specific declaration wins.
    private static void collectOverrides(TypeElement owner, Map<String, AnnotationMirror> overrides) {
        for (var override : Jpa.repeated(owner, "AttributeOverride")) {
            if (Jpa.value(override, "column") instanceof AnnotationMirror column) {
                overrides.putIfAbsent((String) Jpa.value(override, "name"), column);
            }
        }
        for (var override : Jpa.repeated(owner, "AssociationOverride")) {
            var columns = Jpa.values(override, "joinColumns");
            if (columns.size() == 1) {
                overrides.putIfAbsent((String) Jpa.value(override, "name"), (AnnotationMirror) columns.getFirst());
            }
        }
    }

    private static List<TypeElement> hierarchy(TypeElement root) {
        var mapped = new ArrayList<TypeElement>();
        var visited = new HashSet<TypeElement>();
        for (var current = root; visited.add(current); ) {
            if (current == root || Jpa.domain(current)) {
                mapped.add(current);
            }
            if (!(current.getSuperclass() instanceof DeclaredType parent)) {
                break;
            }
            current = (TypeElement) parent.asElement();
        }
        return mapped;
    }

    // An explicit @Access applies only to its own declaration. Infer the shared default
    // from the remaining mappings, preferring the identifier when available.
    private static boolean defaultAccess(List<TypeElement> hierarchy, boolean fallback) {
        Boolean inferred = null;
        for (var owner : hierarchy) {
            if (Jpa.has(owner, "Access")) {
                continue;
            }
            for (var member : owner.getEnclosedElements()) {
                boolean getter = member instanceof ExecutableElement method && getter(method) != null;
                if ((!getter && member.getKind() != ElementKind.FIELD) || member.getModifiers().contains(Modifier.STATIC)
                        || !Jpa.mapped(member) || Jpa.has(member, "Access") || Jpa.has(member, "Transient")) {
                    continue;
                }
                if (Jpa.id(member)) {
                    return getter;
                }
                if (inferred == null) {
                    inferred = getter;
                }
            }
        }
        return inferred != null ? inferred : fallback;
    }

    Property singleId() {
        var ids = properties.values().stream().filter(p -> Jpa.id(p.member())).toList();
        return ids.size() == 1 ? ids.get(0) : null;
    }

    private void addConstraint(AnnotationMirror constraint) {
        List<Property> parts = new ArrayList<>();
        for (Object column : Jpa.values(constraint, "columnNames")) {
            List<Property> matching = properties.values().stream()
                    .filter(p -> p.column().equalsIgnoreCase(column.toString())).toList();
            // A partial constraint never establishes uniqueness.
            if (matching.size() != 1 || parts.contains(matching.get(0))) {
                return;
            }
            parts.add(matching.get(0));
        }
        if (parts.size() == 1) {
            unique.add(parts.get(0).name());
        } else if (!parts.isEmpty()) {
            compound.add(parts);
        }
    }

    private static boolean propertyAccess(Element element, boolean fallback) {
        Object access = Jpa.value(Jpa.annotation(element, "Access"), "value");
        return access == null ? fallback : access.toString().equals("PROPERTY");
    }

    private static String getter(ExecutableElement method) {
        if (method.getKind() != ElementKind.METHOD || !method.getParameters().isEmpty()
                || !method.getTypeParameters().isEmpty() || method.getReturnType().getKind() == TypeKind.VOID) {
            return null;
        }
        String name = method.getSimpleName().toString();
        if (name.startsWith("get") && name.length() > 3) {
            name = name.substring(3);
        } else if (name.startsWith("is") && name.length() > 2
                && method.getReturnType().getKind() == TypeKind.BOOLEAN) {
            name = name.substring(2);
        } else {
            return null;
        }
        return name.length() > 1 && Character.isUpperCase(name.charAt(1))
                ? name : Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }
}
