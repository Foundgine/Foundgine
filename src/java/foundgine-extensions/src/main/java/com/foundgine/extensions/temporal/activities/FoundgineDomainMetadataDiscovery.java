package com.foundgine.extensions.temporal.activities;

import com.foundgine.extensions.temporal.hosting.FoundgineDomainMetadataCatalog;
import com.foundgine.workflow.IntentDomainMetadata;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Activity-side discovery. The immutable return value is recorded by the workflow engine for replay. */
public final class FoundgineDomainMetadataDiscovery {
    private final FoundgineDomainMetadataCatalog catalog;
    private final IntentDomainMetadata.Client client;

    public FoundgineDomainMetadataDiscovery(FoundgineDomainMetadataCatalog catalog, IntentDomainMetadata.Client client) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
        this.client = Objects.requireNonNull(client, "client");
    }

    public List<IntentDomainMetadata.Document> discover() {
        var results = new ArrayList<IntentDomainMetadata.Document>();
        for (var registration : catalog.registrations()) {
            var document = Objects.requireNonNull(client.fetch(registration.baseAddress()), "domain metadata response");
            if (!IntentDomainMetadata.SCHEMA.equals(document.schema()))
                throw new FoundgineActivityFailureException("Unsupported domain metadata schema from " + registration.domain(),
                        null, "DomainMetadataSchemaInvalid", true);
            if (!registration.domain().equalsIgnoreCase(document.domain()))
                throw new FoundgineActivityFailureException("Domain metadata identity mismatch. Configured '" + registration.domain()
                        + "', endpoint returned '" + document.domain() + "'.", null, "DomainMetadataIdentityMismatch", true);
            if (document.fingerprint() == null || !document.fingerprint().matches("[a-fA-F0-9]{64}"))
                throw new FoundgineActivityFailureException("Domain metadata from " + registration.domain()
                        + " has no valid SHA-256 fingerprint", null, "DomainMetadataFingerprintInvalid", true);
            results.add(document);
        }
        return List.copyOf(results);
    }
}
