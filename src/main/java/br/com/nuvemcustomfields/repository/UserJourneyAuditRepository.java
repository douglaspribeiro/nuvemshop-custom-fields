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
    // Check the route as well as the handler name so renamed and historical actions stay protected.
    String EXPIRED = """
            a.occurredAt < :routineCutoff
            and a.selectedPlan is null
            and lower(concat(a.route, ' ', a.action)) not like '%billing%'
            and lower(concat(a.route, ' ', a.action)) not like '%payment%'
            and lower(concat(a.route, ' ', a.action)) not like '%checkout%'
            and lower(concat(a.route, ' ', a.action)) not like '%subscription%'
            and lower(concat(a.route, ' ', a.action)) not like '%subscribe%'
            and lower(concat(a.route, ' ', a.action)) not like '%upgrade%'
            and lower(concat(a.route, ' ', a.action)) not like '%reactivat%'
            and lower(concat(a.route, ' ', a.action)) not like '%paywith%'
            and lower(concat(a.route, ' ', a.action)) not like '%pix%'
            and lower(concat(a.route, ' ', a.action)) not like '%renewal%'
            and lower(concat(a.route, ' ', a.action)) not like '%refund%'
            and lower(concat(a.route, ' ', a.action)) not like '%chargeback%'
            and lower(concat(a.route, ' ', a.action)) not like '%coupon%'
            and lower(concat(a.route, ' ', a.action)) not like '%financ%'
            and (a.occurredAt < :importantCutoff
                 or (a.outcome = 'COMPLETED' and (
                     (a.method = 'GET' and a.action in (
                         'AdminController.index', 'AdminController.products', 'AdminController.help',
                         'AdminController.dashboard', 'AdminEmbeddedController.embedded'))
                     or (a.method = 'POST' and a.action in (
                         'AdminEmbeddedController.createSession', 'MerchantRateBoxController.display'))
                 )))
            """;

    @Query("""
            select a from UserJourneyAudit a
            where (:storeId is null or a.storeId = :storeId)
              and (:outcome is null or a.outcome = :outcome)
              and (:actor is null or a.actor = :actor)
            order by a.occurredAt desc, a.id desc
            """)
    Slice<UserJourneyAudit> search(Long storeId, String outcome, String actor, Pageable pageable);

    @Query("select a.id from UserJourneyAudit a where " + EXPIRED + " order by a.occurredAt, a.id")
    List<Long> findExpiredIds(@Param("routineCutoff") Instant routineCutoff,
            @Param("importantCutoff") Instant importantCutoff, Pageable pageable);

    @Transactional
    @Modifying
    @Query("delete from UserJourneyAudit a where a.id in :ids and " + EXPIRED)
    int deleteExpiredIds(@Param("ids") List<Long> ids, @Param("routineCutoff") Instant routineCutoff,
            @Param("importantCutoff") Instant importantCutoff);
}
