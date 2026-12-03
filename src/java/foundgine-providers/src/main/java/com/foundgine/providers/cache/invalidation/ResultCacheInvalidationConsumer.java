package com.foundgine.providers.cache.invalidation;

import com.foundgine.providers.outbox.FoundgineOutboxMessage;
import com.foundgine.runtime.execution.PropagatingResultCache;
import com.foundgine.runtime.execution.ResultCacheInvalidationOutcome;

/**
 * Receiving side: call {@link #handle} from the broker subscription of every replica. Idempotent (the cache
 * de-duplicates by event id). Throws when the event cannot be applied so the broker or outbox redelivers it.
 */
public final class ResultCacheInvalidationConsumer {
    private final PropagatingResultCache cache;

    public ResultCacheInvalidationConsumer(PropagatingResultCache cache) {
        if (cache == null) throw new IllegalArgumentException("cache is required");
        this.cache = cache;
    }

    /**
     * @return the outcome, or {@code null} when the message is for another topic
     * @throws IllegalArgumentException malformed payload; dead-letter it, retrying cannot help
     */
    public ResultCacheInvalidationOutcome handle(FoundgineOutboxMessage message) {
        if (message == null) throw new IllegalArgumentException("message is required");
        if (!ResultCacheInvalidationMessages.TOPIC.equals(message.topic())) return null;
        return cache.applyRemote(ResultCacheInvalidationMessages.parse(message.payloadJson()));
    }
}
