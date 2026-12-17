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

package example;

import com.x2whisp.BetterRepository;
import jakarta.persistence.*;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.NoRepositoryBean;

@MappedSuperclass
abstract class Identified<K> {
    @Id K id;
    @Column(unique = true) String reference;
}

@Entity
@Inheritance(strategy = InheritanceType.JOINED)
@AttributeOverride(name = "reference", column = @Column(name = "account_ref"))
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"account_ref", "tenant"}))
abstract class Account extends Identified<UUID> {
    String tenant;
}

@Entity(name = "CatalogUser")
class User extends Account {
    String username;
}

@Entity
class ServiceAccount extends Account {
    String endpoint;
}

@NoRepositoryBean
interface KeyedRepository<K, T> extends JpaRepository<T, K> {}

@NoRepositoryBean
interface UuidRepository<T> extends KeyedRepository<UUID, T> {}

@BetterRepository
public interface UserRepository extends UuidRepository<User> {}

@BetterRepository
interface AccountRepository extends UuidRepository<Account> {}
