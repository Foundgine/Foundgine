package com.foundgine.federation.stitching;

/** An owner write API (snapshots and mutation steps): its service id, the environment variable that overrides its URL, and the default URL. */
public record OwnerEndpoint(String serviceId, String environmentVariable, String defaultUrl) {}
