package com.foundgine.federation;

/** Stable authorization failure contract shared by in-process and remote domain adapters. */
public class DomainAccessDeniedException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public DomainAccessDeniedException(String message) { super(message); }
}
