package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.service.GlobalReleaseFlags.Flag;
import org.springframework.stereotype.Component;

@Component
public class LivePreviewAccess {

    private final GlobalReleaseFlags flags;

    public LivePreviewAccess(GlobalReleaseFlags flags) {
        this.flags = flags;
    }

    public boolean allows(Long storeId) {
        return storeId != null && storeId > 0 && flags.enabled(Flag.LIVE_PREVIEW);
    }
}
