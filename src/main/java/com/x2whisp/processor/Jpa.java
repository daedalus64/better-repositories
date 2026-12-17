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

import java.util.List;
import javax.lang.model.element.AnnotationMirror;
import javax.lang.model.element.AnnotationValue;
import javax.lang.model.element.Element;

/** Reads source and binary metadata without loading application or persistence classes. */
final class Jpa {
    private Jpa() {}

    static boolean has(Element element, String name) {
        return annotation(element, name) != null;
    }

    static boolean mapped(Element element) {
        for (var annotation : element.getAnnotationMirrors()) {
            String name = annotation.getAnnotationType().toString();
            if (name.startsWith("jakarta.persistence.") || name.startsWith("javax.persistence.")) {
                return true;
            }
        }
        return false;
    }

    static List<AnnotationMirror> repeated(Element element, String name) {
        var single = annotation(element, name);
        return single != null ? List.of(single) : values(annotation(element, name + "s"), "value").stream()
                .map(AnnotationMirror.class::cast).toList();
    }

    static AnnotationMirror annotation(Element element, String name) {
        for (AnnotationMirror annotation : element.getAnnotationMirrors()) {
            String type = annotation.getAnnotationType().toString();
            if (type.equals("jakarta.persistence." + name) || type.equals("javax.persistence." + name)) {
                return annotation;
            }
        }
        return null;
    }

    static Object value(AnnotationMirror annotation, String key) {
        if (annotation != null) {
            for (var entry : annotation.getElementValues().entrySet()) {
                if (entry.getKey().getSimpleName().contentEquals(key)) {
                    return entry.getValue().getValue();
                }
            }
        }
        return null;
    }

    static List<?> values(AnnotationMirror annotation, String key) {
        if (value(annotation, key) instanceof List<?> array) {
            return array.stream().map(v -> ((AnnotationValue) v).getValue()).toList();
        }
        return List.of();
    }

    static boolean id(Element element) {
        return has(element, "Id") || has(element, "EmbeddedId");
    }

    static boolean domain(Element element) {
        return has(element, "Entity") || has(element, "MappedSuperclass");
    }
}
