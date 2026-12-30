package br.com.nuvemcustomfields.conversion;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

interface ConversionCampaignRepository extends JpaRepository<ConversionCampaign, Long> {
    List<ConversionCampaign> findAllByInstallationIdOrderByIdDesc(String installationId);

    Optional<ConversionCampaign> findByIdAndInstallationId(long id, String installationId);

    @Query("""
            select c from ConversionCampaign c where c.installationId = :installationId
            and c.enabled = true and c.publishedAt is not null and :productId member of c.publishedProducts
            order by c.id
            """)
    List<ConversionCampaign> findPublishedByProduct(@Param("installationId") String installationId,
                                                    @Param("productId") long productId);
}
