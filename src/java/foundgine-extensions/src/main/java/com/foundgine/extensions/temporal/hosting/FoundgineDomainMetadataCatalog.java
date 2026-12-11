package com.foundgine.extensions.temporal.hosting;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** Host-owned domain API registrations. Caller-supplied intents can never choose discovery URLs. */
public final class FoundgineDomainMetadataCatalog {
    public record Registration(String domain, URI baseAddress) {}
    private final List<Registration> registrations = new ArrayList<>();

    public synchronized FoundgineDomainMetadataCatalog add(String domain, URI baseAddress) {
        if (domain == null || domain.isBlank()) throw new IllegalArgumentException("domain is required");
        Objects.requireNonNull(baseAddress, "baseAddress");
        String scheme = baseAddress.getScheme() == null ? "" : baseAddress.getScheme().toLowerCase(Locale.ROOT);
        if (!baseAddress.isAbsolute() || !(scheme.equals("http") || scheme.equals("https")) ||
                baseAddress.getUserInfo() != null)
            throw new IllegalArgumentException("Domain API base address must be absolute HTTP(S) without embedded credentials");
        if (registrations.stream().anyMatch(x -> x.domain().equalsIgnoreCase(domain)))
            throw new IllegalArgumentException("Domain API '" + domain + "' is already registered");
        registrations.add(new Registration(domain, baseAddress));
        return this;
    }

    public synchronized List<Registration> registrations() {
        return registrations.stream().sorted(Comparator.comparing(Registration::domain)).toList();
    }
}
