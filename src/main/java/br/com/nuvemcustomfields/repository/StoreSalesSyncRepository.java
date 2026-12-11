package br.com.nuvemcustomfields.repository;

import br.com.nuvemcustomfields.entity.StoreSalesSync;
import java.time.Instant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

public interface StoreSalesSyncRepository extends JpaRepository<StoreSalesSync, Long> {
    @Modifying
    @Transactional
    @Query("""
            update StoreSalesSync s set s.lastError = :pending, s.lastAttemptAt = null
            where s.storeId = :storeId and s.lastError = :observedError
              and (s.lastAttemptAt = :observedAttempt or (s.lastAttemptAt is null and :observedAttempt is null))
              and exists (select 1 from Store store where store.storeId = s.storeId
                  and store.accessToken = :accessToken and store.uninstalledAt is null
                  and store.erasureRequestedAt is null and store.accessBlockedAt is null)
            """)
    int queueRetry(long storeId, String observedError, Instant observedAttempt, String accessToken, String pending);
}
