package dev.chronoforge.job;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Read-side access to jobs (Spring Data JPA). Write paths use JdbcTemplate elsewhere.
 */
public interface JobRepository extends JpaRepository<Job, UUID> {

    List<Job> findByStatusOrderByCreatedAtDesc(JobStatus status, Pageable pageable);

    List<Job> findAllByOrderByCreatedAtDesc(Pageable pageable);

    Optional<Job> findByIdempotencyKey(String idempotencyKey);
}
