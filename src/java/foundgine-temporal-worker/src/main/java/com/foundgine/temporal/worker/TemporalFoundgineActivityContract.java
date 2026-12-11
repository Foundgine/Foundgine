package com.foundgine.temporal.worker;

import com.foundgine.extensions.temporal.contracts.FoundgineActivityPolicy;
import com.foundgine.extensions.temporal.contracts.FoundgineIntentHookRequest;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationRequest;
import com.foundgine.extensions.temporal.contracts.FoundgineOperationResult;
import com.foundgine.workflow.IntentDomainMetadata;
import io.temporal.activity.ActivityInterface;
import io.temporal.activity.ActivityMethod;
import java.util.List;

/** Activities called by the deterministic Temporal workflow implementation. */
@ActivityInterface
public interface TemporalFoundgineActivityContract {
    @ActivityMethod(name = "foundgine.domain-metadata.discover")
    List<IntentDomainMetadata.Document> discoverDomainMetadata(FoundgineActivityPolicy policy);

    @ActivityMethod(name = "foundgine.operation.execute")
    FoundgineOperationResult execute(FoundgineOperationRequest request);

    @ActivityMethod(name = "foundgine.intent.hook")
    void executeIntentHook(FoundgineIntentHookRequest request);
}
