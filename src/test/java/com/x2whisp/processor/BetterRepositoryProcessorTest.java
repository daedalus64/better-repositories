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

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.DocTrees;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.data.domain.Pageable;
import static org.junit.jupiter.api.Assertions.*;

class BetterRepositoryProcessorTest {
    @TempDir Path output;

    @Test
    void attachesBehaviorToEveryGeneratedOverloadAndPreservesHandwrittenJavadoc() throws IOException {
        String input = """
                package sample;
                import javax.persistence.*;
                @Embeddable class Address { String city; }
                @Entity class Owner { @Id long key; }
                @Entity @Table(uniqueConstraints = @UniqueConstraint(columnNames = {"rank", "label"}))
                class Item {
                    @Id long id;
                    @Column(unique = true) String label;
                    int rank;
                    @Embedded Address address;
                    @ManyToOne Owner owner;
                    java.time.LocalDate published;
                    java.time.Instant updated;
                    boolean checkedIn;
                }
                @com.x2whisp.BetterRepository(Item.class)
                interface Items {
                    /** Uses the custom lookup. */
                    default boolean existsByLabel(String label) { return false; }
                }
                """;
        var compiler = ToolProvider.getSystemJavaCompiler();
        var models = new ArrayList<RepositoryModel>();
        var edits = new RepositorySources(models::add);
        var source = javax.tools.SimpleJavaFileObject.forSource(output.resolve("Items.java").toUri(), input);
        var options = List.of("--release", "25", "-classpath", System.getProperty("java.class.path"));
        try (var files = compiler.getStandardFileManager(null, null, null)) {
            assertTrue(edits.analyze(compiler, files, null, options, List.of(source)));
            var enriched = edits.apply(source);
            assertEquals(input.lines().count(), enriched.getCharContent(false).toString().lines().count());
            var task = (JavacTask) compiler.getTask(null, files, null, options, null, List.of(enriched));
            var trees = DocTrees.instance(task);
            var unit = task.parse().iterator().next();
            var repository = (ClassTree) unit.getTypeDecls().getLast();
            var comments = new HashMap<String, String>();
            for (var member : repository.getMembers()) {
                if (member instanceof MethodTree method) {
                    String key = method.getName() + "/" + method.getParameters().size();
                    String comment = trees.getDocComment(TreePath.getPath(unit, method));
                    assertNotNull(comment, key);
                    comments.put(key, comment.strip());
                }
            }
            assertEquals("Uses the custom lookup.", comments.remove("existsByLabel/1"));
            var generated = models.getFirst().methods();
            assertEquals(generated.size(), comments.size());
            for (var method : generated) {
                String key = method.name() + "/" + method.types().size();
                assertEquals(method.documentation(), comments.get(key), key);
            }
            assertTrue(comments.get("findByLabel/1").contains("empty Optional"));
            assertTrue(comments.get("findByLabelContaining/2").contains("requested page"));
            assertTrue(comments.get("findByRankGreaterThanEqual/1").contains("at least"));
            assertTrue(comments.get("deleteByRankLessThan/1").contains("number deleted"));
            assertTrue(comments.get("existsByRankAndLabel/2").contains("rank equals value0 and label equals value1"));
            assertTrue(comments.get("findByAddress_CityStartingWith/1").contains("address.city starts with"));
            assertTrue(comments.get("findByOwnerId/1").contains("owner.key"));
            assertTrue(comments.get("findByPublishedOlderThan/1").contains("days"));
            assertTrue(comments.get("findByUpdatedYoungerThan/2").contains("milliseconds"));
            assertTrue(comments.get("findByCheckedIn/1").contains("Delegates to findByCheckedInEquals"));
        }
    }

    @Test
    void preservesSourceAndEnrichesNestedAndSiblingDeclarationsOnJava25() throws Exception {
        compile(true, """
                @Entity class Item { @Id long id; String label; int price; }
                @BetterRepository(include = "label")
                interface Outer extends Repository<Item, Long> {
                    // Closing braces here } or inside strings must not affect insertion.
                    default String marker() { return "🧭 }"; }
                    @BetterRepository(include = "price")
                    interface Nested extends Repository<Item, Long> { /* } */ }
                }
                @BetterRepository interface Sibling extends Repository<Item, Long> {\\u007d
                class Caller {
                    void query(Outer outer, Outer.Nested nested, Sibling sibling) {
                        outer.findByLabel("café");
                        nested.findByPriceLessThan(3);
                        sibling.findByPriceGreaterThan(1);
                    }
                }
                """);
        assertEquals(ClassFile.JAVA_25_VERSION,
                ClassFile.of().parse(output.resolve("sample/Outer.class")).majorVersion());
        try (var loader = loader()) {
            var outer = loader.loadClass("sample.Outer");
            var nested = loader.loadClass("sample.Outer$Nested");
            assertThrows(NoSuchMethodException.class, () -> outer.getMethod("findByPrice", int.class));
            assertThrows(NoSuchMethodException.class, () -> nested.getMethod("findByLabel", String.class));
        }
        try (var paths = Files.walk(output)) {
            assertEquals(List.of(output.resolve("Fixture.java")),
                    paths.filter(p -> p.toString().endsWith(".java")).toList());
        }
    }

    @Test
    void enrichesOnlyAnnotatedTypesAndPreservesCustomMethods() throws Exception {
        compile(true, """
                @Entity class User {
                    @Id long id;
                    @Column(unique = true) String login;
                    static String constant;
                    transient String scratch;
                    @Transient String session;
                    String password;
                    int score;
                    java.time.Instant created;
                }
                interface Base<T> extends Repository<T, Long> {
                    List<T> findByScoreGreaterThan(int threshold);
                }
                @BetterRepository(exclude = "password")
                interface Users extends Base<User> {
                    default boolean existsByLogin(String login) { return false; }
                    Optional<User> findByLogin(String login);
                    List<User> findByLogin(int other);
                }
                interface Plain extends Base<User> {}
                class Caller {
                    Optional<User> use(Users users) { return users.findByLoginEqualTo("x"); }
                }
                """);
        try (var loader = loader()) {
            Class<?> users = loader.loadClass("sample.Users");
            assertTrue(users.getDeclaredMethod("existsByLogin", String.class).isDefault());
            assertEquals(Optional.class, users.getMethod("findByLoginEqualTo", String.class).getReturnType());
            assertEquals(List.class, users.getMethod("findByLogin", int.class).getReturnType());
            assertEquals("sample.Base", users.getMethod("findByScoreGreaterThan", int.class)
                    .getDeclaringClass().getName());
            assertNotNull(users.getDeclaredMethod("findByScoreGreaterThan", int.class, Pageable.class));
            assertTrue(users.getMethod("findByCreatedOlderThan", long.class).isDefault());
            assertThrows(NoSuchMethodException.class, () -> users.getMethod("findByLogin", String.class, Pageable.class));
            for (String skipped : List.of("Id", "Scratch", "Constant", "Session", "Password")) {
                assertFalse(Arrays.stream(users.getDeclaredMethods()).anyMatch(m -> m.getName().startsWith("findBy" + skipped)));
            }
            assertEquals(0, loader.loadClass("sample.Plain").getDeclaredMethods().length);
        }
    }

    @Test
    void resolvesGetterAccessAndPrecompiledGenericEntityHierarchy() throws Exception {
        compile(true, """
                @MappedSuperclass abstract class Root<T> {
                    @Id public abstract Long getKey();
                    public abstract T getRank();
                }
                @Entity @Table(uniqueConstraints = {
                    @UniqueConstraint(columnNames = "user_name"),
                    @UniqueConstraint(columnNames = {"user_name", "missing"})})
                abstract class Account extends Root<Integer> {
                    String ignored;
                    @Column(name = "user_name") public abstract String getUserName();
                    @Transient public abstract String getSession();
                    public abstract boolean isActive();
                }
                """);
        compile(true, """
                @BetterRepository(Account.class) abstract class Accounts {
                    Optional<Account> byName(String name) { return findByUserName(name); }
                }
                """);
        try (var loader = loader()) {
            var accounts = loader.loadClass("sample.Accounts");
            assertTrue(Modifier.isAbstract(accounts.getMethod("findByRankLessThan", Integer.class).getModifiers()));
            assertFalse(Modifier.isAbstract(accounts.getMethod("findByUserNameEqualTo", String.class).getModifiers()));
            assertEquals(boolean.class, accounts.getMethod("existsByActive", boolean.class).getReturnType());
            assertFalse(Arrays.stream(accounts.getDeclaredMethods()).map(m -> m.getName())
                    .anyMatch(n -> n.contains("Ignored") || n.contains("Session") || n.contains("Missing")));
        }
    }

    @Test
    void bindsPrecompiledRepositoryAndEntityParentsAcrossUnmappedClasses() throws Exception {
        compile(true, """
                interface Keyed<K, T> extends Repository<T, K> {
                    List<T> findByTenant(String tenant);
                }
                interface ByUuid<E> extends Keyed<UUID, E> {}
                interface Extra {}
                @Embeddable class Details {
                    String scratch;
                    public String getCity() { return ""; }
                }
                @MappedSuperclass @Access(AccessType.PROPERTY)
                abstract class Record<K, V> {
                    @Id public abstract K getKey();
                    public abstract V getScore();
                    @Embedded public abstract Details getDetails();
                }
                abstract class Intermediate<T> extends Record<UUID, T> {
                    String nonPersistent;
                }
                @Entity @Inheritance abstract class Account extends Intermediate<Integer> {
                    @Column(name = "tenant_name") private String tenant;
                    public String getComputed() { return ""; }
                }
                """);
        compile(true, """
                @Entity abstract class User extends Account {
                    String login;
                    @Transient String session;
                }
                @BetterRepository interface Users extends Extra, ByUuid<User> {}
                class Caller {
                    List<User> byScore(Users users) { return users.findByScoreGreaterThan(5); }
                    List<User> byCity(Users users) { return users.findByDetails_CityContaining("er"); }
                    List<User> byLogin(Users users) { return users.findByLogin("a"); }
                }
                """);
        try (var loader = loader()) {
            var users = loader.loadClass("sample.Users");
            assertEquals("sample.Keyed", users.getMethod("findByTenant", String.class).getDeclaringClass().getName());
            assertEquals("org.springframework.data.domain.Page<sample.User>", users
                    .getDeclaredMethod("findByTenant", String.class, Pageable.class).getGenericReturnType().getTypeName());
            for (String skipped : List.of("Key", "NonPersistent", "Computed", "Details_Scratch", "Session")) {
                assertFalse(Arrays.stream(users.getDeclaredMethods()).anyMatch(m -> m.getName().startsWith("findBy" + skipped)), skipped);
            }
        }
    }

    @Test
    void appliesColumnAndJoinOverridesToEachConcreteMappingIndependently() throws Exception {
        compile(true, """
                @Entity class Owner { @Id UUID id; }
                @MappedSuperclass class Root {
                    @Id long id;
                    @Column(unique = true) String code;
                    String tenant;
                    @ManyToOne Owner owner;
                }
                @Entity
                @AttributeOverrides({
                    @AttributeOverride(name = "code", column = @Column(name = "product_code")),
                    @AttributeOverride(name = "tenant", column = @Column(name = "org_name"))})
                @AssociationOverride(name = "owner", joinColumns = @JoinColumn(name = "owner_id", unique = true))
                @Table(uniqueConstraints = @UniqueConstraint(columnNames = {"org_name", "product_code"}))
                class Product extends Root {}
                @Entity class Customer extends Root {}
                @BetterRepository interface Products extends Repository<Product, Long> {}
                @BetterRepository interface Customers extends Repository<Customer, Long> {}
                class Caller {
                    List<Product> products(Products products) { return products.findByCode("p"); }
                    Optional<Product> key(Products products) { return products.findByTenantAndCode("a", "p"); }
                    Optional<Product> owner(Products products, UUID id) { return products.findByOwnerId(id); }
                    Optional<Customer> customer(Customers customers) { return customers.findByCode("c"); }
                }
                """);
    }

    @Test
    void retainsInheritedIdentifierAndUniquenessWhenGettersAreImplemented() throws Exception {
        compile(true, """
                @MappedSuperclass abstract class Base<K> {
                    @Id public abstract K getKey();
                    @Column(unique = true) public abstract String getReference();
                }
                @Entity class Contact extends Base<UUID> {
                    @Override public UUID getKey() { return null; }
                    @Override public String getReference() { return ""; }
                }
                @Entity class Message { @Id long id; @ManyToOne Contact sender; }
                @BetterRepository interface Contacts extends Repository<Contact, UUID> {}
                @BetterRepository interface Messages extends Repository<Message, Long> {}
                class Caller {
                    Optional<Contact> byRef(Contacts contacts) { return contacts.findByReference("a"); }
                    List<Message> bySender(Messages messages, UUID id) { return messages.findBySenderId(id); }
                }
                """);
        try (var loader = loader()) {
            var contacts = loader.loadClass("sample.Contacts");
            assertThrows(NoSuchMethodException.class, () -> contacts.getMethod("findByKey", java.util.UUID.class));
        }
    }

    @Test
    void keepsGenericDomainAndResolvesEmbeddedTypesAndSelfReferences() throws Exception {
        compile(true, """
                @Embeddable class Key { String family; int sequence; }
                @Embeddable class Detail<T> { T label; }
                @MappedSuperclass class Named { String name; }
                @Entity class Node extends Named {
                    @EmbeddedId Key key;
                    @Embedded Detail<String> detail;
                    @ManyToOne Node parent;
                    java.time.ZonedDateTime changed;
                    java.time.OffsetDateTime updated;
                    java.util.Date original;
                }
                @BetterRepository interface NamedRepo<T extends Named> extends Repository<T, Key> {}
                @BetterRepository interface Nodes extends NamedRepo<Node> {}
                class Caller {
                    List<Node> byParent(Nodes nodes, Key key) { return nodes.findByParentId(key); }
                    List<Node> byLabel(Nodes nodes) { return nodes.findByDetail_LabelContaining("a"); }
                }
                """);
        try (var loader = loader()) {
            var nodes = loader.loadClass("sample.Nodes");
            assertEquals("java.util.List<T>", loader.loadClass("sample.NamedRepo")
                    .getMethod("findByName", String.class).getGenericReturnType().getTypeName());
            assertNotNull(nodes.getMethod("findByKey_SequenceGreaterThan", int.class));
            assertNotNull(nodes.getMethod("findByOriginalBefore", java.util.Date.class));
            assertThrows(NoSuchMethodException.class, () -> nodes.getMethod("findByOriginalOlderThan", long.class));
            assertTrue(nodes.getMethod("findByChangedYoungerThan", long.class, Pageable.class).isDefault());
        }
    }

    @Test
    void filtersPropertiesAndAvoidsAmbiguousDerivedQueries() throws Exception {
        var messages = compile(true, """
                @Entity @Table(uniqueConstraints = @UniqueConstraint(columnNames = {"tenant", "checkedIn"}))
                class Visit {
                    @Id long id;
                    String tenant;
                    boolean checkedIn;
                    String readAndWrite;
                    String ignored;
                    String secret;
                }
                @org.springframework.data.repository.RepositoryDefinition(domainClass = Visit.class, idClass = Long.class)
                @BetterRepository(include = {"tenant", "checkedIn", "readAndWrite", "secret"}, exclude = "secret")
                interface Visits {}
                """);
        assertTrue(messages.contains("Skipping 'readAndWrite'"), messages);
        try (var loader = loader()) {
            var visits = loader.loadClass("sample.Visits");
            assertTrue(visits.getMethod("findByTenantAndCheckedIn", String.class, boolean.class).isDefault());
            assertTrue(visits.getMethod("existsByCheckedIn", boolean.class).isDefault());
            assertFalse(Arrays.stream(visits.getDeclaredMethods()).map(m -> m.getName())
                    .anyMatch(n -> n.contains("Secret") || n.contains("ReadAndWrite") || n.contains("Ignored")));
        }
    }

    @Test
    void inaccessibleTypesAndRawCollectionsDoNotBreakOtherQueries() throws Exception {
        String diagnostics = compile(true, """
                @Entity class Product {
                    @Id long id;
                    private enum Internal { ONE }
                    private Internal state;
                    enum Visibility { HIDDEN, SHOWN }
                    Visibility visibility;
                    @ElementCollection List raw;
                }
                @BetterRepository interface Products extends Repository<Product, Long> {}
                """);
        assertTrue(diagnostics.contains("is inaccessible"), diagnostics);
        assertTrue(diagnostics.contains("Skipping raw collection"), diagnostics);
        try (var loader = loader()) {
            var products = loader.loadClass("sample.Products");
            assertNotNull(products.getMethod("findByVisibility", loader.loadClass("sample.Product$Visibility")));
            assertFalse(Arrays.stream(products.getDeclaredMethods()).anyMatch(m -> m.getName().contains("State")));
        }
    }

    @Test
    void emitsActionableDiagnostics() throws IOException {
        String errors = compile(false, """
                @Entity class A { @Id long id; }
                @Entity class B { @Id long id; }
                @BetterRepository interface Unknown {}
                @BetterRepository interface Wrong extends Repository<String, Long> {}
                @BetterRepository(A.class) interface Mismatch extends Repository<B, Long> {}
                @BetterRepository(A.class) class Concrete {}
                """);
        assertTrue(errors.contains("Cannot infer the entity"), errors);
        assertTrue(errors.contains("Expected an @Entity"), errors);
        assertTrue(errors.contains("conflicts with repository domain"), errors);
        assertTrue(errors.contains("interface or abstract class"), errors);
    }

    private URLClassLoader loader() throws IOException {
        return new URLClassLoader(new URL[] { output.toUri().toURL() }, getClass().getClassLoader());
    }

    private String compile(boolean expected, String code) throws IOException {
        String input = """
                package sample;
                import java.util.*;
                import javax.persistence.*;
                import org.springframework.data.repository.Repository;
                import com.x2whisp.BetterRepository;
                """ + code;
        Path file = Files.writeString(output.resolve("Fixture.java"), input);
        var compiler = ToolProvider.getSystemJavaCompiler();
        var messages = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(messages, null, null)) {
            String classpath = output + java.io.File.pathSeparator + System.getProperty("java.class.path");
            var options = List.of("--release", "25", "-classpath", classpath, "-d", output.toString());
            var sources = files.getJavaFileObjects(file);
            var edits = new RepositorySources();
            boolean success = edits.analyze(compiler, files, messages, options, sources);
            if (success) {
                var enriched = edits.apply(sources.iterator().next());
                success = compiler.getTask(null, files, messages, options, null, List.of(enriched)).call();
            }
            assertEquals(expected, success, () -> messages.getDiagnostics().toString());
        }
        assertEquals(input, Files.readString(file));
        return messages.getDiagnostics().toString();
    }
}
