package com.enterprise.orchestration;

import java.util.List;
import java.util.Map;

/**
 * Language-neutral contracts of the open-intent stitch (contracts/schemas/open-intent-*.v1.json).
 *
 * <p>A {@link Plan} is data: fragments written in each domain's semantic names, plus the edges that stitch them. The
 * workflow never sees a domain operation name. Every domain exposes the same generic activity
 * ({@link #READ_ACTIVITY}) on its own task queue and resolves, authorizes and executes the fragment itself.
 */
public final class OpenIntent {
    private OpenIntent() {}

    /** Same activity name on every domain queue; the queue selects the domain. */
    public static final String READ_ACTIVITY = "foundgine.intent.read";

    /**
     * @param id     unique in the plan, {@code [a-z][a-z0-9-]*}; also the name later fragments bind to
     * @param domain a domain registered in the composition; selects the task queue
     * @param after  fragments whose results this one may bind to; every {@code $id.path} reference must be listed here
     * @param intent semantic read intent in the domain's own names. A string that is exactly {@code $in.path} or
     *               {@code $fragmentId.path} is replaced by the value found there; {@code $$x} is the literal {@code $x}.
     */
    public record Fragment(String id, String domain, List<String> after, Map<String, Object> intent) {}

    /** @param input caller-supplied values, addressable as {@code $in.path}. */
    public record Plan(int schemaVersion, String tenantId, String correlationId, Map<String, Object> input,
                       List<Fragment> fragments) {}

    /** What one domain activity receives: the bound intent only. No tokens; the domain applies its own authority. */
    public record FragmentRequest(int schemaVersion, String tenantId, String correlationId, String fragmentId,
                                  Map<String, Object> intent) {}

    public record FragmentResult(Map<String, Object> data) {}

    /** status: Completed. A failed plan ends the workflow Failed instead. order is the execution order of the fragments. */
    public record Result(String status, List<String> order, Map<String, Object> results) {}
}
