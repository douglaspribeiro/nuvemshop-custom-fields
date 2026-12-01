package br.com.nuvemcustomfields.restock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="restock.jobs-enabled",matchIfMissing=true)
class RestockJobs {
    private final RestockQueue queue;
    RestockJobs(RestockQueue queue) { this.queue=queue; }

    @Scheduled(fixedDelayString="${restock.poll-ms:30000}")
    void reconcile() { queue.reconcile(); }

    @Scheduled(fixedDelayString="${restock.cleanup-ms:86400000}")
    void expire() { queue.expire(); }
}
