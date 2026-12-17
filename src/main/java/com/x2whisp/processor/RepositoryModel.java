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
import javax.lang.model.element.TypeElement;

/** Source-independent data for editors. No compiler objects outlive the processing round. */
public record RepositoryModel(String type, String entity, List<Property> properties, List<Method> methods) {
    public record Method(String name, String result, List<String> types, List<String> erased, List<String> parameters,
                         List<Property> properties, String documentation) {}

    public record Property(String owner, String name, String member) {
        static Property of(JpaModel.Property property) {
            var member = property.member();
            var owner = (TypeElement) member.getEnclosingElement();
            return new Property(owner.getQualifiedName().toString(), property.name(), member.getSimpleName().toString());
        }
    }
}
