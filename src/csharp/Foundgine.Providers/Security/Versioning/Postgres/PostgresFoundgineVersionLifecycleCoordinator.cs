using System.Data;
using Foundgine.Runtime.Semantics;
using Npgsql;

namespace Foundgine.Providers.Security.Versioning.Postgres;

/// <summary>PostgreSQL-primary-backed distributed version admission and execution lease coordinator.</summary>
/// <remarks>Operations serialize on the version row and use PostgreSQL clock_timestamp(). The data source must route to a writable primary. Failures fail closed.</remarks>
public sealed class PostgresFoundgineVersionLifecycleCoordinator : IFoundgineVersionLifecycleCoordinator
{
    private readonly NpgsqlDataSource _dataSource;
    private readonly HashSet<string> _versions;

    public PostgresFoundgineVersionLifecycleCoordinator(NpgsqlDataSource dataSource, IEnumerable<string> versions)
    {
        _dataSource = dataSource ?? throw new ArgumentNullException(nameof(dataSource));
        ArgumentNullException.ThrowIfNull(versions);
        _versions = versions.Where(v => !string.IsNullOrWhiteSpace(v)).ToHashSet(StringComparer.OrdinalIgnoreCase);
        if (_versions.Count == 0) throw new ArgumentException("At least one version is required.", nameof(versions));
    }

    public FoundgineVersionLifecycleSnapshot GetSnapshot(string version) => InTransaction(version, (c,t,v) =>
    {
        EnsureVersion(c,t,v);
        using var p = new NpgsqlCommand("SELECT state, fencing_epoch FROM foundgine_version_lifecycle WHERE version_key=@v FOR UPDATE",c,t);
        p.Parameters.AddWithValue("v",v);
        using var r=p.ExecuteReader(); if(!r.Read()) throw new InvalidOperationException("Missing lifecycle row.");
        var state=ParseState(r.GetString(0)); var epoch=r.GetInt64(1); r.Close();
        return new FoundgineVersionLifecycleSnapshot(state,epoch,CountActive(c,t,v));
    });

    public long AcquireLease(string version,string leaseId,TimeSpan leaseDuration)
    {
        ValidateLease(leaseId,leaseDuration); var ms=DurationMs(leaseDuration);
        return InTransaction(version,(c,t,v)=>{
            EnsureVersion(c,t,v); string state; long epoch;
            using(var p=new NpgsqlCommand("SELECT state,fencing_epoch FROM foundgine_version_lifecycle WHERE version_key=@v FOR UPDATE",c,t)){p.Parameters.AddWithValue("v",v);using var r=p.ExecuteReader();if(!r.Read())throw new InvalidOperationException("Missing lifecycle row.");state=r.GetString(0);epoch=r.GetInt64(1);}
            if(state!="ACTIVE")throw new InvalidOperationException($"Version is {state} and cannot admit executions.");
            using(var cleanup=new NpgsqlCommand("DELETE FROM foundgine_version_lifecycle_lease WHERE version_key=@v AND expires_at<=clock_timestamp()",c,t)){cleanup.Parameters.AddWithValue("v",v);cleanup.ExecuteNonQuery();}
            using var insert=new NpgsqlCommand("INSERT INTO foundgine_version_lifecycle_lease(version_key,lease_id,fencing_epoch,expires_at) VALUES(@v,@id,@epoch,clock_timestamp()+(@ms * INTERVAL '1 millisecond'))",c,t);
            insert.Parameters.AddWithValue("v",v);insert.Parameters.AddWithValue("id",leaseId);insert.Parameters.AddWithValue("epoch",epoch);insert.Parameters.AddWithValue("ms",ms);insert.ExecuteNonQuery();return epoch;
        });
    }

    public bool RenewLease(string version,string leaseId,long fencingEpoch,TimeSpan leaseDuration)
    {
        ValidateLease(leaseId,leaseDuration);var ms=DurationMs(leaseDuration);
        return InTransaction(version,(c,t,v)=>{
            EnsureVersion(c,t,v);
            using(var lockCommand=new NpgsqlCommand("SELECT state FROM foundgine_version_lifecycle WHERE version_key=@v FOR UPDATE",c,t)){lockCommand.Parameters.AddWithValue("v",v);var state=(string?)lockCommand.ExecuteScalar()??throw new InvalidOperationException("Missing lifecycle row.");if(state=="RETIRED")return false;}
            using var p=new NpgsqlCommand("UPDATE foundgine_version_lifecycle_lease SET expires_at=clock_timestamp()+(@ms * INTERVAL '1 millisecond') WHERE version_key=@v AND lease_id=@id AND fencing_epoch=@epoch AND expires_at>clock_timestamp()",c,t);
            p.Parameters.AddWithValue("ms",ms);p.Parameters.AddWithValue("v",v);p.Parameters.AddWithValue("id",leaseId);p.Parameters.AddWithValue("epoch",fencingEpoch);return p.ExecuteNonQuery()==1;
        });
    }

    public void ReleaseLease(string version,string leaseId,long fencingEpoch)
    {
        if(string.IsNullOrWhiteSpace(leaseId))throw new ArgumentException("Lease identifier is required.",nameof(leaseId));
        _=InTransaction<object?>(version,(c,t,v)=>{EnsureVersion(c,t,v);LockVersion(c,t,v);using var p=new NpgsqlCommand("DELETE FROM foundgine_version_lifecycle_lease WHERE version_key=@v AND lease_id=@id AND fencing_epoch=@epoch",c,t);p.Parameters.AddWithValue("v",v);p.Parameters.AddWithValue("id",leaseId);p.Parameters.AddWithValue("epoch",fencingEpoch);p.ExecuteNonQuery();return null;});
    }

    public long BeginRetirement(string version)=>InTransaction(version,(c,t,v)=>{
        EnsureVersion(c,t,v);
        using(var p=new NpgsqlCommand("UPDATE foundgine_version_lifecycle SET state='RETIRING',fencing_epoch=fencing_epoch+1 WHERE version_key=@v AND state='ACTIVE' RETURNING fencing_epoch",c,t)){p.Parameters.AddWithValue("v",v);var result=p.ExecuteScalar();if(result is long epoch)return epoch;}
        using var read=new NpgsqlCommand("SELECT state,fencing_epoch FROM foundgine_version_lifecycle WHERE version_key=@v",c,t);read.Parameters.AddWithValue("v",v);using var r=read.ExecuteReader();if(!r.Read())throw new InvalidOperationException("Missing lifecycle row.");if(r.GetString(0)=="RETIRED")throw new InvalidOperationException("Version is already retired.");return r.GetInt64(1);
    });

    public void CompleteRetirement(string version,long fencingEpoch)=>_ = InTransaction<object?>(version,(c,t,v)=>{
        EnsureVersion(c,t,v);string state;long epoch;
        using(var p=new NpgsqlCommand("SELECT state,fencing_epoch FROM foundgine_version_lifecycle WHERE version_key=@v FOR UPDATE",c,t)){p.Parameters.AddWithValue("v",v);using var r=p.ExecuteReader();if(!r.Read())throw new InvalidOperationException("Missing lifecycle row.");state=r.GetString(0);epoch=r.GetInt64(1);}
        if(state=="RETIRED")return null;if(state!="RETIRING"||epoch!=fencingEpoch)throw new InvalidOperationException("Lifecycle state or fencing epoch changed during retirement.");
        using(var cleanup=new NpgsqlCommand("DELETE FROM foundgine_version_lifecycle_lease WHERE version_key=@v AND expires_at<=clock_timestamp()",c,t)){cleanup.Parameters.AddWithValue("v",v);cleanup.ExecuteNonQuery();}
        if(CountActive(c,t,v)!=0)throw new InvalidOperationException("Version still has active distributed leases.");
        using var finish=new NpgsqlCommand("UPDATE foundgine_version_lifecycle SET state='RETIRED' WHERE version_key=@v AND state='RETIRING' AND fencing_epoch=@epoch",c,t);finish.Parameters.AddWithValue("v",v);finish.Parameters.AddWithValue("epoch",fencingEpoch);if(finish.ExecuteNonQuery()!=1)throw new InvalidOperationException("Retirement compare-and-set failed.");return null;
    });

    private T InTransaction<T>(string version,Func<NpgsqlConnection,NpgsqlTransaction,string,T> action)
    {
        var v=RequireVersion(version);
        try{using var c=_dataSource.OpenConnection();using var t=c.BeginTransaction(IsolationLevel.ReadCommitted);try{var result=action(c,t,v);t.Commit();return result;}catch{t.Rollback();throw;}}
        catch(InvalidOperationException){throw;}catch(Exception e){throw new InvalidOperationException("PostgreSQL version lifecycle coordinator unavailable; failing closed.",e);}
    }
    private string RequireVersion(string version)=>!string.IsNullOrWhiteSpace(version)&&_versions.Contains(version)?version.ToUpperInvariant():throw new KeyNotFoundException($"Unknown version '{version}'.");
    private static void EnsureVersion(NpgsqlConnection c,NpgsqlTransaction t,string v){using var p=new NpgsqlCommand("INSERT INTO foundgine_version_lifecycle(version_key,state,fencing_epoch) VALUES(@v,'ACTIVE',1) ON CONFLICT(version_key) DO NOTHING",c,t);p.Parameters.AddWithValue("v",v);p.ExecuteNonQuery();}
    private static void LockVersion(NpgsqlConnection c,NpgsqlTransaction t,string v){using var p=new NpgsqlCommand("SELECT version_key FROM foundgine_version_lifecycle WHERE version_key=@v FOR UPDATE",c,t);p.Parameters.AddWithValue("v",v);if(p.ExecuteScalar() is null)throw new InvalidOperationException("Missing lifecycle row.");}
    private static int CountActive(NpgsqlConnection c,NpgsqlTransaction t,string v){using var p=new NpgsqlCommand("SELECT count(*) FROM foundgine_version_lifecycle_lease WHERE version_key=@v AND expires_at>clock_timestamp()",c,t);p.Parameters.AddWithValue("v",v);return checked((int)(long)(p.ExecuteScalar()??0L));}
    private static FoundgineModelLifecycleState ParseState(string state)=>state switch{"ACTIVE"=>FoundgineModelLifecycleState.Active,"RETIRING"=>FoundgineModelLifecycleState.Retiring,"RETIRED"=>FoundgineModelLifecycleState.Retired,_=>throw new InvalidOperationException("Unknown PostgreSQL lifecycle state.")};
    private static long DurationMs(TimeSpan d){var ms=Math.Ceiling(d.TotalMilliseconds);if(ms<1||ms>int.MaxValue)throw new ArgumentOutOfRangeException(nameof(d));return (long)ms;}
    private static void ValidateLease(string id,TimeSpan d){if(string.IsNullOrWhiteSpace(id))throw new ArgumentException("Lease identifier is required.",nameof(id));_=DurationMs(d);}
}
