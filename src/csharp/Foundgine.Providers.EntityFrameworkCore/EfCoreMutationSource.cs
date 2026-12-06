using System.Diagnostics.CodeAnalysis;
using Microsoft.EntityFrameworkCore.Storage;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Providers.Orm;
using Microsoft.EntityFrameworkCore;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Providers.EntityFrameworkCore;

/// <summary>EF Core binding of <see cref="IOrmMutationSource"/>: tracked queries and the unit of work of a <see cref="DbContext"/>.</summary>
public sealed class EfCoreMutationSource : IOrmMutationSource
{
    private readonly DbContext _context;

    public EfCoreMutationSource(DbContext context) =>
        _context = context ?? throw new ArgumentNullException(nameof(context));

    public void ValidateVersionFence(ExecutionContext context)
    {
        ArgumentNullException.ThrowIfNull(context);
        if (!context.HasVersionFence) return;

        var version = context.VersionFenceVersion;
        var epoch = context.VersionFenceEpoch;
        var leaseId = context.VersionFenceLeaseId;
        if (string.IsNullOrWhiteSpace(version) || epoch is null || string.IsNullOrWhiteSpace(leaseId))
            throw new InvalidOperationException("Incomplete version fence: version, epoch, and lease identifier are required.");

        var connection = _context.Database.GetDbConnection();
        var transaction = _context.Database.CurrentTransaction?.GetDbTransaction();
        if (transaction is null || transaction.Connection != connection)
            throw new InvalidOperationException("Version-fenced EF Core mutations require an active transaction on the same DbContext connection.");
        if (!string.Equals(_context.Database.ProviderName, "Npgsql.EntityFrameworkCore.PostgreSQL", StringComparison.Ordinal))
            throw new NotSupportedException("Version-fenced EF Core mutations currently require the PostgreSQL provider.");

        using var command = connection.CreateCommand();
        command.Transaction = transaction;
        command.CommandText = "SELECT state, fencing_epoch FROM foundgine_version_lifecycle WHERE version_key = @version FOR SHARE";
        var parameter = command.CreateParameter();
        parameter.ParameterName = "@version";
        parameter.Value = version.ToUpperInvariant();
        command.Parameters.Add(parameter);
        using var reader = command.ExecuteReader();
        if (!reader.Read()
            || !string.Equals(reader.GetString(0), "ACTIVE", StringComparison.Ordinal)
            || reader.GetInt64(1) != epoch.Value)
            throw new InvalidOperationException("Mutation rejected: version lifecycle state or fencing epoch is no longer active.");
        reader.Close();

        using var leaseCommand = connection.CreateCommand();
        leaseCommand.Transaction = transaction;
        leaseCommand.CommandText = "SELECT lease_id FROM foundgine_version_lifecycle_lease WHERE version_key = @version AND lease_id = @lease_id AND fencing_epoch = @epoch AND expires_at > clock_timestamp() FOR SHARE";
        var versionParameter = leaseCommand.CreateParameter(); versionParameter.ParameterName = "@version"; versionParameter.Value = version.ToUpperInvariant(); leaseCommand.Parameters.Add(versionParameter);
        var leaseParameter = leaseCommand.CreateParameter(); leaseParameter.ParameterName = "@lease_id"; leaseParameter.Value = leaseId; leaseCommand.Parameters.Add(leaseParameter);
        var epochParameter = leaseCommand.CreateParameter(); epochParameter.ParameterName = "@epoch"; epochParameter.Value = epoch.Value; leaseCommand.Parameters.Add(epochParameter);
        if (leaseCommand.ExecuteScalar() is null)
            throw new InvalidOperationException("Mutation rejected: distributed version lease is missing, expired, or fenced.");
    }

    public IOrmTransaction BeginTransaction()
    {
        var ambient = _context.Database.CurrentTransaction;
        return ambient is not null
            ? new JoinedTransaction(ambient, _context)
            : new OwnedTransaction(_context.Database.BeginTransaction(), _context);
    }

    public IQueryable<TEntity> TrackedQuery<[DynamicallyAccessedMembers(OrmEntityMembers.Required)] TEntity>() where TEntity : class => _context.Set<TEntity>();
    public void Add<[DynamicallyAccessedMembers(OrmEntityMembers.Required)] TEntity>(TEntity entity) where TEntity : class => _context.Set<TEntity>().Add(entity);
    public void Remove<[DynamicallyAccessedMembers(OrmEntityMembers.Required)] TEntity>(TEntity entity) where TEntity : class => _context.Set<TEntity>().Remove(entity);
    public int SaveChanges() => _context.SaveChanges();

    private sealed class OwnedTransaction(
        Microsoft.EntityFrameworkCore.Storage.IDbContextTransaction inner,
        DbContext context) : IOrmTransaction
    {
        public void Commit() => inner.Commit();
        public void Rollback()
        {
            try { inner.Rollback(); }
            finally { context.ChangeTracker.Clear(); }
        }
        public void Dispose() => inner.Dispose(); // disposing an uncommitted EF transaction rolls it back
    }

    /// <summary>
    /// The application retains commit ownership, but a failed Foundgine batch must still abort the ambient
    /// transaction. A no-op rollback would let a caller accidentally commit a partially applied batch.
    /// </summary>
    private sealed class JoinedTransaction(
        Microsoft.EntityFrameworkCore.Storage.IDbContextTransaction inner,
        DbContext context) : IOrmTransaction
    {
        public void Commit() { } // only the transaction owner may commit
        public void Rollback()
        {
            try { inner.Rollback(); } // failure poisons the caller's whole transaction
            finally { context.ChangeTracker.Clear(); }
        }
        public void Dispose() { } // ownership remains with the caller
    }
}

/// <summary>Executes mutation batches against a <see cref="DbContext"/> inside one transaction.</summary>
public sealed class EfCoreMutationExecutionProvider : IMutationBatchExecutionProvider, IMutationSecurityConformanceEvaluator
{
    private readonly OrmMutationExecutionProvider _inner;

    public EfCoreMutationExecutionProvider(DbContext context, OrmRegistry registry) =>
        _inner = new OrmMutationExecutionProvider(FoundgineEfCore.ProviderName, new EfCoreMutationSource(context), registry);

    public MutationBatchResult ExecuteBatch(ExecutionMutationIR ir, ExecutionContext context) =>
        _inner.ExecuteBatch(ir, context);

    public MutationBatchResult ExecuteBatch(ExecutionMutationIR ir, ExecutionContext context, CancellationToken cancellationToken) =>
        _inner.ExecuteBatch(ir, context, cancellationToken);

    public MutationSecurityConformanceResult Evaluate(ExecutionMutationIR ir) => _inner.Evaluate(ir);
}
