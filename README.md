# Better Repositories

Add query methods to an existing Spring Data JPA repository at compile time. You can call them in the same build. Your source files stay unchanged.

[Maven setup](#maven-setup) · [Compiler behavior](#compiler-behavior) · [Annotation options](#annotation-options) · [Query methods](#query-methods) · [VS Code](#vs-code) · [Troubleshooting](#troubleshooting) · [Development](#development)

## Example

```java
import com.x2whisp.BetterRepository;
import org.springframework.data.jpa.repository.JpaRepository;

@BetterRepository(exclude = "passwordHash")
public interface UserRepository extends JpaRepository<User, Long> {}
```

Suppose `User` has a unique `String email`, an `int score` and an `Instant createdAt`. The compiler adds methods for those properties and skips `passwordHash`.

```java
Optional<User> user = users.findByEmail("alex@example.org");
Page<User> leaders = users.findByScoreGreaterThan(100, PageRequest.of(0, 20));
List<User> recent = users.findByCreatedAtYoungerThan(Duration.ofHours(1).toMillis());
```

## Maven setup

### 1. Install the compiler locally

Run these commands from the Better Repositories project root. Check that `mvn -version` reports a **full JDK 25 or newer**, even if your application uses a compiler toolchain.

```sh
mvn -version
mvn clean install
```

### 2. Configure your application's POM

Keep your Spring Data JPA dependencies and merge the XML below into your existing `pom.xml`. Use the same Better Repositories version in both places.

| Where the JAR goes | What it does |
| --- | --- |
| Project dependencies, with `provided` scope | Makes `@BetterRepository` available to your Java code at compile time. |
| Maven Compiler Plugin dependencies | Lets Maven load `BetterRepositoriesCompiler` when you set `compilerId` to `better-repositories`. |

```xml
<properties>
    <maven.compiler.release>25</maven.compiler.release>
    <better-repositories.version>1.0.0-SNAPSHOT</better-repositories.version>
</properties>

<dependencies>
    <dependency>
        <groupId>com.x2whisp</groupId>
        <artifactId>better-repositories</artifactId>
        <version>${better-repositories.version}</version>
        <scope>provided</scope>
    </dependency>
</dependencies>

<build>
    <plugins>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-compiler-plugin</artifactId>
            <version>3.16.0</version>
            <configuration>
                <compilerId>better-repositories</compilerId>
            </configuration>
            <dependencies>
                <dependency>
                    <groupId>com.x2whisp</groupId>
                    <artifactId>better-repositories</artifactId>
                    <version>${better-repositories.version}</version>
                </dependency>
            </dependencies>
        </plugin>
    </plugins>
</build>
```

### 3. Compile the application

Annotate a repository as shown in the [example](#example), then run the following command from your application's root.

```sh
mvn clean test
```

Keep processors such as Lombok in `annotationProcessorPaths`. The [sample application POM](src/it/spring-data/pom.xml) shows how the two work together. Better Repositories requires no runtime dependency or JVM module flags.

## Compiler behavior

The Maven Compiler Plugin selects [`BetterRepositoriesCompiler`](src/main/java/com/x2whisp/maven/BetterRepositoriesCompiler.java) through `compilerId`. The compiler uses the public Java compiler and compiler tree APIs in two passes.

1. **Analysis** — The compiler resolves the entity, reads its persistent properties and checks existing method signatures. It plans the missing methods and their Javadoc. The entity and its mappings must be available at this stage.
2. **Compilation** — `javac` compiles the updated repository declarations alongside the other source files. Application processors such as Lombok run during this pass. The generated methods appear in the repository's class file.

| Build setting | Behavior |
| --- | --- |
| In-process compilation | The compiler adds methods in memory. |
| Forked compilation, including a toolchain that forks `javac` | The compiler writes temporary copies of changed files and removes them after compilation. |
| `<proc>none</proc>` | Maven uses standard compilation with annotation processing and repository generation disabled. |

### Existing methods and overloads

**Handwritten methods take precedence.** The compiler checks declared and inherited methods, including default methods. It compares the method name and parameter types after resolving generic arguments and applying type erasure.

For example, if you already implement `default List<User> findByEmail(String email)` and `email` is non-unique, the compiler keeps your implementation. It can still add `findByEmail(String, Pageable)` and `findByEmailContaining(String)`.

## Annotation options

Use [`@BetterRepository`](src/main/java/com/x2whisp/BetterRepository.java) on a repository interface for a Spring Data proxy. An abstract class can also receive the signatures. A concrete subclass must implement the abstract methods.

| Usage | Effect |
| --- | --- |
| `@BetterRepository` | Infer the entity from `Repository<T, ID>` or `@RepositoryDefinition(domainClass = …)` and include all supported properties. |
| `@BetterRepository(User.class)` | Specify the entity explicitly. Conflicting entity declarations fail compilation. |
| `@BetterRepository(include = {"email", "score"})` | Limit generation to the listed top-level properties. |
| `@BetterRepository(exclude = "passwordHash")` | Omit the property, its nested paths and any compound key that uses it. Exclusions take precedence over inclusions. |

Explicit entity selection alone does not register a Spring bean. The compiler recognizes both `jakarta.persistence` and `javax.persistence`. It follows field or getter access and skips static, transient, `@Transient` and simple identifier members.

### Repository and entity inheritance

Only the repository that should receive generated methods needs `@BetterRepository`. The compiler follows intermediate interfaces and abstract classes, including compiled dependencies. It resolves the domain argument even when a parent reorders parameters or fixes the identifier type.

```java
@NoRepositoryBean
interface KeyedRepository<K, T> extends JpaRepository<T, K> {}

@NoRepositoryBean
interface UuidRepository<T> extends KeyedRepository<UUID, T> {}

@BetterRepository
interface UserRepository extends UuidRepository<User> {}
```

If you annotate the generic base itself, bind its domain parameter to an entity or mapped superclass. For example, `interface BaseRepo<T extends Audited> extends JpaRepository<T, Long>` retains `T` in generated return types.

In the [working example](src/it/spring-data/src/main/java/example/UserRepository.java), `User` extends the entity `Account`, which extends the mapped superclass `Identified<UUID>`.

| Property declared on | Generated call on `UserRepository` | Result |
| --- | --- | --- |
| `User` | `findByUsername("alex")` | `List<User>` |
| `Account` | `findByTenant("north")` | `List<User>` |
| `Identified<UUID>` | `findByReference("shared")` | `List<User>` |

A repository for `Account` can query common properties across subtypes. Properties specific to a sibling stay out of both APIs.

The compiler resolves generic arguments through unmapped ancestors but skips their fields. It honors class-specific `@Access` settings, inherited identifiers, top-level `@AttributeOverride` and single-column `@AssociationOverride` mappings. The same `include` and `exclude` rules apply to inherited properties.

## Query methods

### Return types

| Operation | Return type | Behavior |
| --- | --- | --- |
| Find all matches | `List<T>` | Returns all entities that match the predicate. |
| Find a page | `Page<T>` | Accepts a final `Pageable` argument. |
| Find a unique match | `Optional<T>` | Returns an empty result if no entity matches the key. |
| Check existence | `boolean` | Returns true if any entity matches. |
| Delete matches | `long` | Returns the number deleted. Run inside a write transaction. |

### Supported properties

| Property | Examples |
| --- | --- |
| String | `findByNameContaining`, `findByNameStartingWith`, `findByNameEndingWith`, `existsByNameContaining`, `deleteByNameContaining` |
| Numeric primitive, wrapper, BigInteger, BigDecimal | `findByPriceGreaterThan`, `findByPriceLessThanEqual`, `existsByPriceLessThan`, `deleteByPriceGreaterThan` |
| Dates and timestamps | `findByCreatedAtBefore`, `existsByCreatedAtAfter`, `deleteByCreatedAtBefore` |
| String, number, time, boolean, character, enum, UUID, URI, Locale, Currency, TimeZone | `findByStatus`, `findByStatusEqualTo`, `existsByStatus`, `deleteByStatus` |
| Entity reference | `findByAuthor`, `findByAuthorId`, `existsByAuthorId`, `deleteByAuthorId` |
| Embedded value or embedded identifier | `findByAddress_CityContaining`, `findByKey_SequenceGreaterThan` |
| Typed collection | `findByTagsContains(tag)`, `findByTagsContains(tags, pageable)`, `existsByTagsContains(tags)`, `deleteByTagsContains(tags)` |
| Compound unique constraint | `findByTenantAndEmail`, `existsByTenantAndEmail` in declared column order |

### Matching rules

- **Equality lookups** ending in `EqualTo` delegate to Spring-compatible equality predicates. Range and substring finders support pagination even on unique properties.
- **Unique keys** come from `@Column(unique = true)`, `@JoinColumn(unique = true)`, `@OneToOne` and `@Table(uniqueConstraints = …)`. Specify column names when database and Java names differ. A compound finder requires every column to resolve.
- **Relative time queries** use `OlderThan(long)` and `YoungerThan(long)`. Pass days for `LocalDate` and milliseconds for `Instant`, `LocalDateTime`, `OffsetDateTime` and `ZonedDateTime`. Both methods exclude the exact cutoff calculated from the type's `now()`.
- **Top-level collection overloads** match any supplied element. Their JPQL uses Spring's entity name expression and a correlated subquery to avoid duplicates. Deletion calls the single-element delete once per distinct argument. For large inputs, consider a purpose-built query.

## VS Code

Install the [Better Repositories VSIX](vscode/better-repositories-1.0.2.vsix) through **Extensions → … → Install from VSIX…** and reload the window. The [companion extension](vscode/README.md) requires Red Hat Java in Standard mode with JDK 25 or newer.

| Action | Result |
| --- | --- |
| **F2** on an entity or field | Rename the matching repository or generated query calls. Use **Shift+Enter** to preview. |
| **Ctrl+Space** after `users.` | Browse generated methods and their overloads. |
| Hover over a generated method | Read the behavior of each overload. |
| **F12** on a generated method | Open the mapped property. |

Each generated method has a Javadoc comment in the source passed to the compiler. The extension displays the same descriptions. The comments stay out of the original Java files and compiled bytecode.

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| Maven cannot load the compiler | Check the plugin dependency, the installed artifact version and the exact `compilerId` in [Maven setup](#maven-setup). |
| Maven cannot resolve any generated methods | Check that the repository has `@BetterRepository`, processing is enabled and Maven runs on a full JDK 25+. |
| A property is missing | Check the compiler warnings, JPA access mode, property filters and existing signatures. Types and getters generated by other processors may be unavailable during analysis. |
| A method is missing after an entity change | Run `mvn clean test` to rebuild the repository against the current entity. |
| VS Code underlines a call that Maven accepts | The editor's Java compiler may still report generated calls as undefined. Delegate builds to Maven. |

Use handwritten queries for unsupported property types, references with multiple `@Id` members and property names that Spring would split into separate predicates.

## Development

### Compiler tests

Run `mvn test` for compiler tests or `mvn clean verify` for the full suite. The [integration fixture](src/it/spring-data) compiles calls to repository methods and Lombok getters in the same source file, then executes the Spring Data proxy against Hibernate and H2.

After verification, inspect the compiled interface with `javap`.

```sh
javap -classpath target/it/spring-data/target/classes example.BookRepository
```

### VS Code extension

1. Use Node.js 24 and JDK 25+. Set `JAVA_HOME` to the JDK and `REDHAT_JAVA_HOME` to the installed Red Hat Java extension directory.
2. Run `mvn clean install` from the project root.
3. From `vscode/`, run `npm ci`, then `npm test` for the isolated language-server test and `npm run package` to build the installer.

## License

Copyright 2026 Michael Feldmeier. Licensed under the [Apache License, Version 2.0](LICENSE).
