package com.foundgine.core.semantic.resolution.clarification;

/** Caller-safe choice. Its request-local id is not an execution or authorization token. */
public record ClarificationChoice(String id, String label) { }
