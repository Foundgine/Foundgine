package com.foundgine.runtime.capabilities;

import com.foundgine.runtime.FoundgineOptions;

public final class GroundingFoundgineOptionsExtensions {
    private GroundingFoundgineOptionsExtensions() {}

    public static FoundgineOptions useGrounding(FoundgineOptions options) {
        return options.enable(Grounding.class, new Grounding());
    }

    public static FoundgineOptions disableGrounding(FoundgineOptions options) {
        return options.disable(Grounding.class);
    }
}
