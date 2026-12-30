package br.com.nuvemcustomfields.conversion;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface ConversionCampaignRepository extends JpaRepository<ConversionCampaign, Long> {
    List<ConversionCampaign> findAllByInstallationIdOrderByIdDesc(String installationId);

    Optional<ConversionCampaign> findByIdAndInstallationId(long id, String installationId);

    @Query("""
            select distinct c from ConversionCampaign c join c.publishedProducts p
            where c.installationId = :installationId and c.enabled = true and c.id <> :campaignId
            and c.publishedBanner.startsAt < :ends and c.publishedBanner.endsAt > :starts and p in :products
            """)
    List<ConversionCampaign> findOverlappingBanners(@Param("installationId") String installationId,
                                                    @Param("campaignId") long campaignId,
                                                    @Param("products") Set<Long> products,
                                                    @Param("starts") Instant starts, @Param("ends") Instant ends);

    @Query("""
            select c from ConversionCampaign c where c.installationId = :installationId
            and c.enabled = true and c.publishedAt is not null and :productId member of c.publishedProducts
            order by c.id
            """)
    List<ConversionCampaign> findPublishedByProduct(@Param("installationId") String installationId,
                                                    @Param("productId") long productId);
}
