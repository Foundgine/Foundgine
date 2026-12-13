package com.foundgine.federation.stitching;

import com.foundgine.federation.sync.Federation;
import com.foundgine.federation.sync.OutboxRelay;
import com.foundgine.federation.sync.ProjectionConsumer;
import com.foundgine.federation.sync.SyncPlan;
import com.foundgine.federation.sync.Transport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;

/** I/O of the stitching workflow. Touches only the composite's database; other services are reached by API and events. */
public final class StitchingActivitiesImpl implements StitchingActivities, AutoCloseable {
    /** An owner write API to snapshot, with a credential holding its write claim for one tenant. */
    public record SnapshotTarget(URI endpoint, String token) {}

    @FunctionalInterface
    public interface ConnectionFactory { Connection open() throws Exception; }

    private final SyncPlan plan;
    private final String serviceId;
    private final Transport transport;
    private final ConnectionFactory connect;
    private final List<SnapshotTarget> owners;
    private final HttpClient http;
    private final boolean relayOutbox;
    private final Object gate = new Object();
    private final String instance;

    private Connection connection;
    private ProjectionConsumer projection;
    private Transport.TransportConsumer consumer;

    public StitchingActivitiesImpl(SyncPlan plan, String serviceId, Transport transport, ConnectionFactory connect,
                                   List<SnapshotTarget> owners, HttpClient http, boolean relayOutbox) {
        this.plan = plan;
        this.serviceId = serviceId;
        this.transport = transport;
        this.connect = connect;
        this.owners = owners;
        this.http = http;
        this.relayOutbox = relayOutbox;
        this.instance = Federation.instanceId(serviceId);
    }

    @Override
    public void requestSnapshots() {
        try {
            snapshotAll();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while requesting snapshots", e);
        }
    }

    private void snapshotAll() throws IOException, InterruptedException {
        for (var owner : owners) {
            var request = HttpRequest.newBuilder(owner.endpoint().resolve("/api/snapshot"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", "Bearer " + owner.token())
                    .POST(HttpRequest.BodyPublishers.noBody()).build();
            var response = http.send(request, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() / 100 != 2)
                throw new IOException("snapshot request to " + owner.endpoint() + " returned HTTP " + response.statusCode());
        }
    }

    @Override
    public int stitchBatch() {
        return locked(p -> {
            if (consumer == null) consumer = transport.consumer(p.group(), p.topics());
            return p.run(consumer, 500, 2, Duration.ofSeconds(1));
        });
    }

    @Override
    public int checkCompleteness() { return locked(p -> p.checkCompleteness(null).size()); }

    @Override
    public int publishCompositeEvents() {
        return locked(p -> relayOutbox ? new OutboxRelay(plan, serviceId, connection, transport).drain() : 0);
    }

    private int locked(Function<ProjectionConsumer, Integer> action) {
        synchronized (gate) {
            try {
                if (projection == null) {
                    connection = connect.open();
                    projection = new ProjectionConsumer(plan, serviceId, connection, transport, instance);
                }
                return action.apply(projection);
            } catch (Exception | Error failure) {
                // Drop connection and consumer: the retry resumes from the last committed offset.
                close();
                if (failure instanceof RuntimeException r) throw r;
                if (failure instanceof Error e) throw e;
                throw new IllegalStateException(failure);
            }
        }
    }

    @Override
    public void close() {
        synchronized (gate) {
            try { if (consumer != null) consumer.close(); } catch (RuntimeException ignored) { }
            try { if (connection != null) connection.close(); } catch (Exception ignored) { }
            consumer = null;
            connection = null;
            projection = null;
        }
    }
}
