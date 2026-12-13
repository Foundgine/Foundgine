package com.foundgine.federation.stitching;

/** An owner write API to snapshot: the environment variable that overrides its URL, and the default URL. */
public record OwnerEndpoint(String environmentVariable, String defaultUrl) {}
