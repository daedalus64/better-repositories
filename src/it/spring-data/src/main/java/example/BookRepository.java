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
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.NoRepositoryBean;

@MappedSuperclass
abstract class RecordBase<T> {
    @Id Long id;
    T edition;
}

@Embeddable
class Location {
    String city;
}

@Entity
class Publisher {
    @Id String code;
}

@Entity(name = "Publication")
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"book_title", "edition"}))
class Book extends RecordBase<Integer> {
    @lombok.Getter @Column(name = "book_title") String title;
    @Column(unique = true) String isbn;
    @Embedded Location location;
    @ManyToOne Publisher publisher;
    @ElementCollection Set<String> tags = new HashSet<>();
    LocalDate published;
    LocalDateTime updated;
    boolean available;
    boolean checkedIn;
    String internalNote;
    @Transient String calculated;
}

@NoRepositoryBean
interface Catalog<ID, T> extends JpaRepository<T, ID> {
    List<T> findByTitleContaining(String value);
}

@BetterRepository(exclude = "internalNote")
public interface BookRepository extends Catalog<Long, Book> {
    Optional<Book> findByIsbn(String isbn);

    // Both calls must resolve in the very compilation that injects the methods.
    default Page<Book> search(String text, Pageable page) {
        return findByTitleContaining(text, page);
    }

    default List<Book> olderBooks() {
        return findByPublishedOlderThan(30);
    }

    default Optional<String> titleByIsbn(String isbn) {
        return findByIsbnEqualTo(isbn).map(Book::getTitle);
    }
}
