package br.com.nuvemcustomfields.repository;

import br.com.nuvemcustomfields.entity.Store;
import br.com.nuvemcustomfields.entity.MerchantInterfacePreference.Choice;
import java.util.Optional;
import org.springframework.data.repository.Repository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface MerchantInterfacePreferenceRepository extends Repository<Store, Long> {
    interface Layout {
        int getLayoutVersion();
        Boolean getLayoutInviteDeclined();
    }

    Optional<Layout> findByStoreId(long storeId);

    default Optional<Choice> findChoice(long storeId) {
        return findByStoreId(storeId).map(layout -> {
            if (layout.getLayoutVersion() == 2) return Choice.PREVIEW;
            Boolean declined = layout.getLayoutInviteDeclined();
            if (declined == null) return null;
            return declined ? Choice.DECLINE : Choice.CLASSIC;
        });
    }

    @Modifying(flushAutomatically = true)
    @Query("update Store s set s.layoutVersion = :version, s.layoutInviteDeclined = :declined where s.storeId = :storeId")
    int updateLayout(long storeId, int version, boolean declined);

    default int setChoice(long storeId, Choice choice) {
        return updateLayout(storeId, choice == Choice.PREVIEW ? 2 : 1, choice == Choice.DECLINE);
    }
}
