package br.com.nuvemcustomfields.conversion;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

interface ConversionInstallationRepository extends JpaRepository<ConversionInstallation, String> {
    Optional<ConversionInstallation> findByStoreId(long storeId);
}
