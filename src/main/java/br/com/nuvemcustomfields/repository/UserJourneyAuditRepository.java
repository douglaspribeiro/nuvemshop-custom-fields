package br.com.nuvemcustomfields.repository;

import br.com.nuvemcustomfields.entity.UserJourneyAudit;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface UserJourneyAuditRepository extends JpaRepository<UserJourneyAudit, Long> {
    @Query("""
            select a from UserJourneyAudit a
            where (:storeId is null or a.storeId = :storeId)
              and (:outcome is null or a.outcome = :outcome)
              and (:actor is null or a.actor = :actor)
            order by a.occurredAt desc, a.id desc
            """)
    Slice<UserJourneyAudit> search(Long storeId, String outcome, String actor, Pageable pageable);

    @Query("""
            select a.id from UserJourneyAudit a
            where a.occurredAt < :cutoff
            order by a.occurredAt, a.id
            """)
    List<Long> findExpiredIds(@Param("cutoff") Instant cutoff, Pageable pageable);

    @Transactional
    @Modifying
    @Query("delete from UserJourneyAudit a where a.id in :ids and a.occurredAt < :cutoff")
    int deleteExpiredIds(@Param("ids") List<Long> ids, @Param("cutoff") Instant cutoff);
}
