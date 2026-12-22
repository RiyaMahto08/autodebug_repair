package com.autodebug.repository;

import com.autodebug.entity.IssueVerificationEntity;
import com.autodebug.model.VerificationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Spring Data JPA Repository for {@link IssueVerificationEntity}.
 */
@Repository
public interface IssueVerificationRepository extends JpaRepository<IssueVerificationEntity, String> {

    List<IssueVerificationEntity> findBySessionIdOrderByLineNumberAsc(String sessionId);

    List<IssueVerificationEntity> findBySessionIdAndVerificationStatus(String sessionId, VerificationStatus status);
}
