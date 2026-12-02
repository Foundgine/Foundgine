package com.foundgine.providers.cache.invalidation;

import com.foundgine.providers.outbox.IFoundgineGatewayOutbox;
import com.foundgine.runtime.execution.IResultCacheInvalidationPublisher;
import com.foundgine.runtime.execution.ResultCacheInvalidation;

/**
 * Sends invalidations through the transactional outbox. The enqueue is idempotent by event id and the dispatcher
 * retries delivery with backoff, so a broker outage delays other replicas instead of losing the event.
 */
public final class OutboxResultCacheInvalidationPublisher implements IResultCacheInvalidationPublisher {
    private final IFoundgineGatewayOutbox outbox;
    private final String tenantId;

    public OutboxResultCacheInvalidationPublisher(IFoundgineGatewayOutbox outbox) {
        this(outbox, ResultCacheInvalidationMessages.DEFAULT_TENANT_ID);
    }

    public OutboxResultCacheInvalidationPublisher(IFoundgineGatewayOutbox outbox, String tenantId) {
        if (outbox == null) throw new IllegalArgumentException("outbox is required");
        if (tenantId == null || tenantId.isBlank()) throw new IllegalArgumentException("tenantId is required");
        this.outbox = outbox;
        this.tenantId = tenantId;
    }

    @Override public void publish(ResultCacheInvalidation invalidation) {
        outbox.enqueue(ResultCacheInvalidationMessages.toMessage(invalidation, tenantId));
    }
}
