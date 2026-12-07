package com.foundgine.runtime.controlplane;

import java.util.function.Consumer;

public final class ToolGovernance {
    private ToolGovernance() {}

    public static ToolCallGovernor create() {
        return create(null);
    }

    public static ToolCallGovernor create(Consumer<ToolGovernanceBuilder> configure) {
        var builder = new ToolGovernanceBuilder();
        if (configure != null) {
            configure.accept(builder);
        }
        return builder.build();
    }
}
