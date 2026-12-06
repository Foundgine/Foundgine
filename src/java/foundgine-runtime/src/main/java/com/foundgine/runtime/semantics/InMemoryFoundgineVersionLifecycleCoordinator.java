package com.foundgine.runtime.semantics;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/** Single-process reference coordinator. Use a shared provider for multi-replica deployments. */
public final class InMemoryFoundgineVersionLifecycleCoordinator implements IFoundgineVersionLifecycleCoordinator {
    private record Lease(Instant expiresAt, long epoch) {}
    private static final class Entry { FoundgineModelLifecycleState state = FoundgineModelLifecycleState.ACTIVE; long epoch = 1; final Map<String, Lease> leases = new HashMap<>(); }
    private final Map<String, Entry> entries = new HashMap<>(); private final Clock clock;
    public InMemoryFoundgineVersionLifecycleCoordinator(Iterable<String> versions) { this(versions, Clock.systemUTC()); }
    public InMemoryFoundgineVersionLifecycleCoordinator(Iterable<String> versions, Clock clock) { this.clock = Objects.requireNonNull(clock); for (String v : versions) entries.put(v, new Entry()); }
    @Override public synchronized FoundgineVersionLifecycleSnapshot getSnapshot(String version) { Entry e=get(version); prune(e); return new FoundgineVersionLifecycleSnapshot(e.state,e.epoch,e.leases.size()); }
    @Override public synchronized long acquireLease(String version,String id,Duration ttl) { validate(id,ttl); Entry e=get(version); prune(e); if(e.state!=FoundgineModelLifecycleState.ACTIVE) throw new IllegalStateException("Version '"+version+"' is "+e.state+" and cannot admit executions."); if(e.leases.containsKey(id)) throw new IllegalStateException("Lease identifier is already in use."); e.leases.put(id,new Lease(clock.instant().plus(ttl),e.epoch)); return e.epoch; }
    @Override public synchronized boolean renewLease(String version,String id,long epoch,Duration ttl) { validate(id,ttl); Entry e=get(version); prune(e); Lease lease=e.leases.get(id); if(e.state==FoundgineModelLifecycleState.RETIRED||lease==null||lease.epoch()!=epoch) return false; e.leases.put(id,new Lease(clock.instant().plus(ttl),lease.epoch())); return true; }
    @Override public synchronized void releaseLease(String version,String id,long epoch) { Entry e=get(version); Lease lease=e.leases.get(id); if(lease!=null&&lease.epoch()==epoch)e.leases.remove(id); }
    @Override public synchronized long beginRetirement(String version) { Entry e=get(version); if(e.state==FoundgineModelLifecycleState.RETIRED)return e.epoch; if(e.state==FoundgineModelLifecycleState.ACTIVE){e.state=FoundgineModelLifecycleState.RETIRING;e.epoch=Math.addExact(e.epoch,1);} return e.epoch; }
    @Override public synchronized void completeRetirement(String version,long epoch) { Entry e=get(version); prune(e); if(e.state==FoundgineModelLifecycleState.RETIRED)return; if(e.state!=FoundgineModelLifecycleState.RETIRING||e.epoch!=epoch)throw new IllegalStateException("Lifecycle state or fencing epoch changed during retirement."); if(!e.leases.isEmpty())throw new IllegalStateException("Version '"+version+"' still has "+e.leases.size()+" distributed lease(s)."); e.state=FoundgineModelLifecycleState.RETIRED; }
    private Entry get(String v){Entry e=entries.get(v);if(e==null)throw new IllegalArgumentException("Unknown version '"+v+"'.");return e;}
    private void prune(Entry e){Instant now=clock.instant();e.leases.values().removeIf(lease->!lease.expiresAt().isAfter(now));}
    private static void validate(String id,Duration ttl){if(id==null||id.isBlank())throw new IllegalArgumentException("Lease identifier is required.");if(ttl==null||ttl.isZero()||ttl.isNegative())throw new IllegalArgumentException("Lease duration must be positive.");}
}
