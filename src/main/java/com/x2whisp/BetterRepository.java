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

package com.x2whisp;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Adds Spring Data query methods to a repository interface or abstract class at compile time.
 * Select {@code better-repositories} as the Maven Compiler Plugin's {@code compilerId}.
 *
 * <h2>Example</h2>
 *
 * <pre>{@code
 * @BetterRepository(exclude = "passwordHash")
 * interface UserRepository extends JpaRepository<User, UUID> {}
 * }</pre>
 *
 * <p>For a string property named {@code email}, the repository gains methods such as
 * {@code findByEmailContaining(String)}, {@code existsByEmail(String)} and
 * {@code deleteByEmail(String)}. The compiler skips {@code passwordHash}.
 *
 * <h2>Selection rules</h2>
 * <ul>
 *   <li>The compiler follows generic repository parents to infer the entity.
 *       Use {@link #value()} to supply the entity explicitly.</li>
 *   <li>Property selection includes inherited mappings.
 *       {@link #exclude()} takes precedence over {@link #include()}.</li>
 *   <li>Declared and inherited methods with matching signatures take precedence,
 *       including default methods. Other overloads are still eligible for generation.</li>
 * </ul>
 *
 * @author Michael Feldmeier
 * @see com.x2whisp.maven.BetterRepositoriesCompiler
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.SOURCE)
public @interface BetterRepository {
    /**
     * Specifies the entity, for example {@code @BetterRepository(User.class)}.
     * An explicit entity must agree with the inferred domain type.
     *
     * @return the entity class, or {@code void.class} to infer it from the repository
     */
    Class<?> value() default void.class;

    /**
     * Limits generation to the named properties, for example
     * {@code @BetterRepository(include = {"email", "score"})}.
     *
     * @return top-level property names, or an empty array for all supported properties
     */
    String[] include() default {};

    /**
     * Omits the named properties even when they appear in {@link #include()}.
     *
     * @return properties to omit along with their nested paths and compound keys
     */
    String[] exclude() default {};
}
