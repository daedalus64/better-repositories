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
import com.x2whisp.processor.JpaModel.Property;
import com.x2whisp.processor.MethodWriter.Parameter;
import com.x2whisp.processor.MethodWriter.Query;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.Element;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.Types;
import javax.tools.Diagnostic;

/** Maps JPA properties to Spring Data predicates. */
final class QueryPlanner {
    private static final Set<String> NUMBERS = Set.of("byte", "short", "int", "long", "float", "double",
            "java.lang.Byte", "java.lang.Short", "java.lang.Integer", "java.lang.Long",
            "java.lang.Float", "java.lang.Double", "java.math.BigDecimal", "java.math.BigInteger");
    private static final Set<String> MODERN_TIME = Set.of("java.time.LocalDate", "java.time.Instant",
            "java.time.LocalDateTime", "java.time.OffsetDateTime", "java.time.ZonedDateTime");
    private static final Set<String> LEGACY_TIME = Set.of("java.util.Date", "java.sql.Date", "java.sql.Timestamp");
    private static final Set<String> SCALARS = Set.of("boolean", "char", "java.lang.Boolean", "java.lang.Character",
            "java.util.UUID", "java.net.URI", "java.util.Locale", "java.util.Currency", "java.util.TimeZone");
    private static final String COLLECTION = "java.util.Collection";
    // PartTree splits these names before looking up the property. Avoid a broken Spring proxy.
    private static final Pattern AMBIGUOUS = Pattern.compile(
            "_|(?:And|Or|OrderBy)(?=[A-Z]|$)|Ignor(?:e|ing)Case");
    private static final Set<String> OPERATORS = Set.of("Between", "Null", "LessThan", "LessThanEqual",
            "GreaterThan", "GreaterThanEqual", "Before", "After", "Like", "StartingWith", "StartsWith",
            "EndingWith", "EndsWith", "Containing", "Contains", "In", "Near", "Within", "Regex",
            "Matches", "Exists", "True", "False", "Not", "Is", "Equals", "Empty");

    private final ProcessingEnvironment processing;
    private final Types types;
    private final TypeElement repository;
    private final MethodWriter methods;
    private final Trees trees;
    private final Scope scope;
    private final Consumer<RepositoryModel> observer;
    private final List<Property> parents = new ArrayList<>();

    QueryPlanner(ProcessingEnvironment processing, TypeElement repository, TypeMirror domain,
                 Consumer<RepositoryModel> observer) {
        this.processing = processing;
        this.types = processing.getTypeUtils();
        this.repository = repository;
        this.observer = observer;
        this.methods = new MethodWriter(processing, repository, domain, observer != null);
        this.trees = Trees.instance(processing);
        this.scope = trees.getScope(trees.getPath(repository));
    }

    String plan(DeclaredType entity, Set<String> included, Set<String> excluded) {
        JpaModel model = new JpaModel(types, entity, false);
        Set<String> configured = new HashSet<>(included);
        configured.addAll(excluded);
        for (String name : configured) {
            if (!model.properties.containsKey(name)) {
                warning("No persistent property named '" + name + "' on " + entity + ".");
            }
        }
        Set<String> selected = new HashSet<>(model.properties.keySet());
        if (!included.isEmpty()) {
            selected.retainAll(included);
        }
        selected.removeAll(excluded);
        var path = new HashSet<Element>();
        path.add(entity.asElement());
        properties(model, "", selected, path);
        for (var key : model.compound) {
            if (key.stream().anyMatch(p -> !selected.contains(p.name()) || ambiguous(p)
                    || !JavaTypes.accessible(trees, scope, p.type()))) {
                continue;
            }
            List<String> names = key.stream().map(p -> capitalize(p.name())).toList();
            String predicate = names.stream().map(QueryPlanner::equalityPredicate).collect(Collectors.joining("And"));
            List<Parameter> parameters = new ArrayList<>();
            List<String> conditions = new ArrayList<>();
            for (Property part : key) {
                String argument = "value" + parameters.size();
                parameters.add(methods.parameter(part.type(), argument));
                conditions.add(part.name() + " equals " + argument);
            }
            methods.origins(key);
            var query = new Query(String.join("And", names), String.join(" and ", conditions));
            methods.unique(query, predicate, parameters);
        }
        if (observer != null) {
            observer.accept(new RepositoryModel(repository.getQualifiedName().toString(),
                    ((TypeElement) entity.asElement()).getQualifiedName().toString(),
                    model.properties.values().stream().map(RepositoryModel.Property::of).toList(),
                    methods.signatures()));
        }
        return methods.source();
    }

    private void properties(JpaModel model, String prefix, Set<String> selected, Set<Element> path) {
        for (Property property : model.properties.values()) {
            if (!selected.contains(property.name()) || Jpa.has(property.member(), "Id")) {
                continue;
            }
            if (ambiguous(property)) {
                warning("Skipping '" + property.name() + "'. Spring Data would split its name. "
                        + "Use a handwritten @Query for this property.");
                continue;
            }
            TypeMirror type = property.type();
            DeclaredType declared = JavaTypes.declared(type);
            String suffix = prefix + capitalize(property.name());
            if (property.embedded() && declared != null) {
                if (path.add(declared.asElement())) {
                    JpaModel nested = new JpaModel(types, declared, property.propertyAccess());
                    parents.add(property);
                    properties(nested, suffix + "_", nested.properties.keySet(), path);
                    parents.removeLast();
                    path.remove(declared.asElement());
                }
                continue;
            }
            if (suffix.equals("Id")) {
                continue; // Spring Data reserves findById, existsById and deleteById for the identifier.
            }
            if (!JavaTypes.accessible(trees, scope, type)) {
                warning("Skipping '" + property.name() + "'. Its type " + type + " is inaccessible here.");
                continue;
            }
            boolean unique = model.unique.contains(property.name());
            parents.add(property);
            methods.origins(parents);
            String field = parents.stream().map(Property::name).collect(Collectors.joining("."));
            parents.removeLast();
            var exact = new Query(suffix, field + " equals the supplied value");
            String raw = JavaTypes.source(types.erasure(type));
            Parameter parameter = methods.parameter(type, "value");
            if (raw.equals("java.lang.String")) {
                equality(exact, parameter, unique);
                var contains = new Query(suffix + "Containing", field + " contains the supplied text");
                methods.finder(contains, parameter, false);
                methods.finder(new Query(suffix + "StartingWith", field + " starts with the supplied text"),
                        parameter, false);
                methods.finder(new Query(suffix + "EndingWith", field + " ends with the supplied text"),
                        parameter, false);
                methods.existsAndDelete(contains, parameter);
            } else if (NUMBERS.contains(raw)) {
                equality(exact, parameter, unique);
                var greater = new Query(suffix + "GreaterThan", field + " is greater than the supplied value");
                var less = new Query(suffix + "LessThan", field + " is less than the supplied value");
                methods.finder(greater, parameter, false);
                methods.finder(less, parameter, false);
                methods.finder(new Query(suffix + "GreaterThanEqual", field + " is at least the supplied value"),
                        parameter, false);
                methods.finder(new Query(suffix + "LessThanEqual", field + " is at most the supplied value"),
                        parameter, false);
                methods.existsAndDelete(greater, parameter);
                methods.existsAndDelete(less, parameter);
            } else if (MODERN_TIME.contains(raw) || LEGACY_TIME.contains(raw)) {
                equality(exact, parameter, unique);
                var before = new Query(suffix + "Before", field + " is strictly before the supplied cutoff");
                var after = new Query(suffix + "After", field + " is strictly after the supplied cutoff");
                methods.finder(before, parameter, false);
                methods.finder(after, parameter, false);
                methods.existsAndDelete(before, parameter);
                methods.existsAndDelete(after, parameter);
                if (MODERN_TIME.contains(raw) && type.getKind() == TypeKind.DECLARED) {
                    relative(suffix, field, parameter);
                }
            } else if (SCALARS.contains(raw)
                    || (declared != null && declared.asElement().getKind() == ElementKind.ENUM)) {
                equality(exact, parameter, unique);
            } else if (declared != null && Jpa.has(declared.asElement(), "Entity")) {
                reference(model, property, suffix, field, parameter, unique, declared);
            } else if (declared != null) {
                DeclaredType collection = JavaTypes.supertype(types, type, COLLECTION);
                if (collection != null) {
                    collection(suffix, field, property, collection, prefix);
                }
            }
        }
    }

    private void equality(Query query, Parameter parameter, boolean unique) {
        exactMatch(query, parameter, unique);
        // "EqualTo" is part of the example's API, but is not a Spring Data keyword.
        methods.alias(query.named(query.suffix() + "EqualTo"), query.suffix(), parameter, unique, false);
    }

    private void exactMatch(Query query, Parameter parameter, boolean unique) {
        String predicate = equalityPredicate(query.suffix());
        var target = query.named(predicate);
        methods.finder(target, parameter, unique);
        methods.existsAndDelete(target, parameter);
        if (!query.suffix().equals(predicate)) {
            methods.alias(query, predicate, parameter, unique, true);
        }
    }

    private static boolean ambiguous(Property property) {
        return AMBIGUOUS.matcher(capitalize(property.name())).find();
    }

    private static String equalityPredicate(String suffix) {
        // For example, "CheckedIn" alone would turn a scalar comparison into an IN clause.
        return OPERATORS.stream().anyMatch(suffix::endsWith) ? suffix + "Equals" : suffix;
    }

    private void relative(String suffix, String field, Parameter time) {
        boolean days = time.type().equals("java.time.LocalDate");
        Parameter age = new Parameter("long", days ? "daysAgo" : "millisAgo");
        String cutoff = time.type() + ".now().minus(" + age.name() + ", java.time.temporal.ChronoUnit."
                + (days ? "DAYS" : "MILLIS") + ")";
        String threshold = days ? "today minus the supplied number of days"
                : "the current time minus the supplied number of milliseconds";
        methods.delegateFinder(new Query(suffix + "OlderThan", field + " is strictly before " + threshold),
                age, false, suffix + "Before", time, cutoff);
        methods.delegateFinder(new Query(suffix + "YoungerThan", field + " is strictly after " + threshold),
                age, false, suffix + "After", time, cutoff);
    }

    private void reference(JpaModel owner, Property property, String suffix, String field, Parameter parameter,
                           boolean unique, DeclaredType target) {
        exactMatch(new Query(suffix, field + " matches the supplied entity"), parameter, unique);
        Property id = new JpaModel(types, target, false).singleId();
        if (id == null || ambiguous(id) || !JavaTypes.accessible(trees, scope, id.type())) {
            return;
        }
        Parameter key = methods.parameter(id.type(), "id");
        boolean shadowed = owner.properties.containsKey(property.name() + "Id");
        String nested = id.name().equals("id") && !shadowed ? suffix + "Id" : suffix + "_" + capitalize(id.name());
        var query = new Query(nested, field + "." + id.name() + " equals the supplied identifier");
        exactMatch(query, key, unique);
        if (!shadowed && !id.name().equals("id")) {
            methods.alias(query.named(suffix + "Id"), nested, key, unique, true);
        }
    }

    private void collection(String suffix, String field, Property property, DeclaredType collection, String prefix) {
        if (collection.getTypeArguments().isEmpty()) {
            warning("Skipping raw collection " + property.name() + ". Declare its element type.");
            return;
        }
        TypeMirror item = collection.getTypeArguments().get(0);
        if (item instanceof WildcardType wildcard) {
            item = wildcard.getExtendsBound();
            if (item == null) {
                return;
            }
        }
        var predicate = new Query(suffix + "Contains", field + " contains the supplied element");
        Parameter element = methods.parameter(item, "element");
        methods.finder(predicate, element, false);
        methods.existsAndDelete(predicate, element);
        if (!prefix.isEmpty()) {
            return;
        }
        if (processing.getElementUtils().getTypeElement("org.springframework.data.jpa.repository.Query") == null) {
            warning("Collection overloads for '" + property.name() + "' require Spring Data JPA.");
            return;
        }
        // MEMBER OF takes one element. Use a correlated subquery for any-of, avoiding duplicate rows.
        Parameter values = new Parameter(COLLECTION + "<" + element.type() + ">", COLLECTION, "values");
        String from = " from #{#entityName} e where exists (select 1 from #{#entityName} o join o."
                + property.name() + " v where o = e and v in ?1)";
        var any = new Query(predicate.suffix(), field + " contains at least one of the supplied elements");
        methods.finder(any, values, false, query("select e" + from));
        methods.exists(any, values, query("select case when count(e) > 0 then true else false end" + from));
        methods.deleteContainingAny(any, values, element);
    }

    private static String query(String jpql) {
        return "@org.springframework.data.jpa.repository.Query(\"" + jpql + "\") ";
    }

    private static String capitalize(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private void warning(String message) {
        processing.getMessager().printMessage(Diagnostic.Kind.WARNING, "@BetterRepository: " + message, repository);
    }
}
