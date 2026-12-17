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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import static org.junit.jupiter.api.Assertions.*;

class BookRepositoryTest {
    @Test
    void springCanCreateAndExecuteTheRepository() {
        try (var factory = Persistence.createEntityManagerFactory("catalog");
             var em = factory.createEntityManager()) {
            var books = new JpaRepositoryFactory(em).getRepository(BookRepository.class);
            em.getTransaction().begin();
            var publisher = new Publisher();
            publisher.code = "sci";
            em.persist(publisher);
            var book = new Book();
            book.id = 1L;
            book.edition = 3;
            book.isbn = "123";
            book.title = "Field Guide";
            book.publisher = publisher;
            book.location = new Location();
            book.location.city = "Berlin";
            book.tags.addAll(List.of("science", "birds"));
            book.published = LocalDate.now().minusYears(1);
            book.updated = LocalDateTime.now().minusHours(2);
            book.available = true;
            em.persist(book);
            em.flush();

            var page = PageRequest.of(0, 1);
            assertEquals(book, books.findByIsbnEqualTo("123").orElseThrow());
            assertEquals("Field Guide", books.titleByIsbn("123").orElseThrow());
            assertEquals(book, books.findByTitleAndEdition("Field Guide", 3).orElseThrow());
            assertTrue(books.existsByTitleAndEdition("Field Guide", 3));
            assertEquals(List.of(book), books.search("Guide", page).getContent());
            assertEquals(List.of(book), books.findByEditionGreaterThanEqual(3));
            assertEquals(List.of(book), books.findByLocation_CityStartingWith("Ber"));
            assertEquals(List.of(book), books.findByPublisherId("sci"));
            assertEquals(List.of(book), books.olderBooks());
            assertEquals(1, books.findByUpdatedOlderThan(1000, page).getTotalElements());
            assertTrue(books.existsByAvailableEqualTo(true));
            assertEquals(List.of(book), books.findByCheckedIn(false));
            assertEquals(List.of(book), books.findByTagsContains("birds"));
            assertTrue(books.existsByTagsContains(List.of("science", "fiction")));
            assertEquals(1, books.findByTagsContains(List.of("science", "birds"), page).getTotalElements());
            assertEquals(0, books.deleteByTagsContains(List.of("fiction")));
            assertEquals(1, books.deleteByTagsContains(List.of("science", "birds", "science")));
            em.flush();
            em.clear();
            assertFalse(books.existsByEditionLessThan(4));
            em.getTransaction().commit();
        }
    }
}
