package com.foundgine.runtime.semantics;

import java.util.Set;

/** Resolves explicitly registered semantic model releases. */
public interface IFoundgineModelCatalog {
    String defaultLabel();
    Set<String> labels();
    FoundgineModelRegistration get(String label);
    FoundgineModelRegistration getDefault();
}
