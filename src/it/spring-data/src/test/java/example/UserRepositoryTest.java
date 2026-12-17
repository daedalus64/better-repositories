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

import jakarta.persistence.Persistence;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import static org.junit.jupiter.api.Assertions.*;

class UserRepositoryTest {
    @Test
    void queriesJoinedEntitiesThroughUnannotatedRepositoryParents() throws Exception {
        assertEquals(0, UuidRepository.class.getDeclaredMethods().length);
        assertEquals(0, KeyedRepository.class.getDeclaredMethods().length);
        assertThrows(NoSuchMethodException.class, () -> AccountRepository.class.getMethod("findByUsername", String.class));
        assertThrows(NoSuchMethodException.class, () -> UserRepository.class.getMethod("findByEndpoint", String.class));
        try (var factory = Persistence.createEntityManagerFactory("catalog");
             var em = factory.createEntityManager()) {
            var repositories = new JpaRepositoryFactory(em);
            var users = repositories.getRepository(UserRepository.class);
            var accounts = repositories.getRepository(AccountRepository.class);
            em.getTransaction().begin();
            var user = new User();
            user.id = UUID.randomUUID();
            user.reference = "shared";
            user.tenant = "north";
            user.username = "alex";
            em.persist(user);
            var service = new ServiceAccount();
            service.id = UUID.randomUUID();
            service.reference = "shared";
            service.tenant = "south";
            em.persist(service);
            em.flush();
            em.clear();

            List<User> matches = users.findByReference("shared");
            assertEquals(List.of(user.id), matches.stream().map(u -> u.id).toList());
            assertEquals(user.id, users.findByReferenceAndTenant("shared", "north").orElseThrow().id);
            assertEquals(user.id, users.findByTenant("north").getFirst().id);
            assertEquals(user.id, users.findByUsername("alex").getFirst().id);
            assertEquals(user.id, users.findById(user.id).orElseThrow().id);
            assertEquals(2, accounts.findByReference("shared").size());
            assertInstanceOf(ServiceAccount.class, accounts.findByReferenceAndTenant("shared", "south").orElseThrow());
            em.getTransaction().commit();
        }
    }
}
