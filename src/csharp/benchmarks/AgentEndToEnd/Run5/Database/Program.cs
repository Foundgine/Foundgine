using Npgsql;
using System.Security.Cryptography;
using System.Text;

var cs = Environment.GetEnvironmentVariable("BankingConnectionString")
         ?? throw new InvalidOperationException("BankingConnectionString is not configured.");

var customers = int.TryParse(
    Environment.GetEnvironmentVariable("TRANSFER_FUNDS_CUSTOMERS"),
    out var c)
    ? c
    : 10;

if (customers < 1)
    throw new ArgumentOutOfRangeException(nameof(customers));

// RUN5_SEED (default 20261202) adds a reproducible, heavy-tailed BACKGROUND data set next to the benchmark pairs: accounts spread
// over owners and tenants with a heavy-tailed number of accounts per owner, and a heavy-tailed number of past transfers per
// account (idempotency + audit rows). Every table gets at least RUN5_MIN_ROWS rows (default 1000). The benchmark pairs
// (run5:{i}:source / run5:{i}:destination) are unchanged, and nothing in the background touches them.
// RUN5_SEED=0 restores the old fixture: only the transfer pairs, empty history.
var seed = int.TryParse(Environment.GetEnvironmentVariable("RUN5_SEED"), out var sd) ? sd : 20261202;
var minRows = int.TryParse(Environment.GetEnvironmentVariable("RUN5_MIN_ROWS"), out var mr) ? mr : 1000;
if (seed < 0 || minRows < 0)
    throw new ArgumentOutOfRangeException(nameof(seed), "RUN5_SEED and RUN5_MIN_ROWS must not be negative.");

var schemaPath = Path.GetFullPath(
    Path.Combine(
        AppContext.BaseDirectory,
        "..",
        "..",
        "..",
        "..",
        "..",
        "..",
        "..",
        "benchmarks",
        "AgentEndToEnd",
        "Fixtures",
        "HighAssurance.Postgres",
        "schema.sql"));

var schema = await File.ReadAllTextAsync(schemaPath);

await using var dataSource = NpgsqlDataSource.Create(cs);
await using var connection = await dataSource.OpenConnectionAsync();

await using (var schemaCommand = new NpgsqlCommand(schema, connection))
{
    await schemaCommand.ExecuteNonQueryAsync();
}

await using (var clear = new NpgsqlCommand(
                 "TRUNCATE banking.transfer_audit, banking.transfer_idempotency, banking.bank_account;",
                 connection))
{
    await clear.ExecuteNonQueryAsync();
}

var actor = Guid.Parse("11111111-1111-1111-1111-111111111111");

await using var tx = await connection.BeginTransactionAsync();

for (var i = 1; i <= customers; i++)
{
    var source = DeterministicGuid($"run5:{i}:source");
    var destination = DeterministicGuid($"run5:{i}:destination");

    await InsertAccount(connection, tx, source, actor);
    await InsertAccount(connection, tx, destination, actor);
}

var background = seed == 0
    ? BackgroundData.Empty
    : BackgroundData.Generate(seed, minAccounts: Math.Max(100, minRows - customers * 2), minTransfers: minRows);

foreach (var account in background.Accounts)
    await InsertBackgroundAccount(connection, tx, account);

foreach (var transfer in background.Transfers)
    await InsertTransfer(connection, tx, transfer, actor);

await tx.CommitAsync();

Console.WriteLine(
    $"Seeded {customers} transfer pairs / {customers * 2} accounts.");
Console.WriteLine(
    $"Background (seed {seed}): {background.Accounts.Count} accounts over {background.OwnerCount} owners, " +
    $"{background.Transfers.Count} past transfers (idempotency and audit rows each); " +
    $"bank_account total {customers * 2 + background.Accounts.Count}.");

static async Task InsertAccount(
    NpgsqlConnection connection,
    NpgsqlTransaction tx,
    Guid id,
    Guid owner)
{
    await using var cmd = new NpgsqlCommand(
        """
        INSERT INTO banking.bank_account(
            id,
            tenant_id,
            owner_id,
            balance,
            pending_transactions,
            regulatory_hold,
            daily_transferred,
            daily_limit,
            is_frozen)
        VALUES (
            @id,
            1,
            @owner,
            1000000,
            0,
            0,
            0,
            100000000,
            false);
        """,
        connection,
        tx);

    cmd.Parameters.AddWithValue("id", id);
    cmd.Parameters.AddWithValue("owner", owner);

    await cmd.ExecuteNonQueryAsync();
}

static Guid DeterministicGuid(string value)
{
    var bytes = SHA256.HashData(Encoding.UTF8.GetBytes(value));
    return new Guid(bytes[..16]);
}

static async Task InsertBackgroundAccount(NpgsqlConnection connection, NpgsqlTransaction tx, BackgroundAccount account)
{
    await using var cmd = new NpgsqlCommand(
        """
        INSERT INTO banking.bank_account(
            id, tenant_id, owner_id, balance, pending_transactions,
            regulatory_hold, daily_transferred, daily_limit, is_frozen)
        VALUES (@id, @tenant, @owner, @balance, 0, 0, 0, 100000000, false);
        """,
        connection,
        tx);

    cmd.Parameters.AddWithValue("id", account.Id);
    cmd.Parameters.AddWithValue("tenant", account.TenantId);
    cmd.Parameters.AddWithValue("owner", account.OwnerId);
    cmd.Parameters.AddWithValue("balance", account.Balance);

    await cmd.ExecuteNonQueryAsync();
}

static async Task InsertTransfer(
    NpgsqlConnection connection, NpgsqlTransaction tx, BackgroundTransfer transfer, Guid actor)
{
    await using (var idempotency = new NpgsqlCommand(
        """
        INSERT INTO banking.transfer_idempotency(
            idempotency_key, actor_id, tenant_id, source_account_id, destination_account_id,
            amount, transfer_id, source_balance, destination_balance, created_at)
        VALUES (@key, @actor, @tenant, @source, @destination, @amount, @transfer, @sourceBalance, @destinationBalance, @at);
        """,
        connection,
        tx))
    {
        idempotency.Parameters.AddWithValue("key", transfer.IdempotencyKey);
        idempotency.Parameters.AddWithValue("actor", actor);
        idempotency.Parameters.AddWithValue("tenant", transfer.TenantId);
        idempotency.Parameters.AddWithValue("source", transfer.SourceId);
        idempotency.Parameters.AddWithValue("destination", transfer.DestinationId);
        idempotency.Parameters.AddWithValue("amount", transfer.Amount);
        idempotency.Parameters.AddWithValue("transfer", transfer.TransferId);
        idempotency.Parameters.AddWithValue("sourceBalance", transfer.SourceBalanceAfter);
        idempotency.Parameters.AddWithValue("destinationBalance", transfer.DestinationBalanceAfter);
        idempotency.Parameters.AddWithValue("at", transfer.CreatedAt);
        await idempotency.ExecuteNonQueryAsync();
    }

    await using var audit = new NpgsqlCommand(
        """
        INSERT INTO banking.transfer_audit(
            transfer_id, action, actor_id, tenant_id, source_account_id, destination_account_id, amount, created_at)
        VALUES (@transfer, 'transferFunds', @actor, @tenant, @source, @destination, @amount, @at);
        """,
        connection,
        tx);

    audit.Parameters.AddWithValue("transfer", transfer.TransferId);
    audit.Parameters.AddWithValue("actor", actor);
    audit.Parameters.AddWithValue("tenant", transfer.TenantId);
    audit.Parameters.AddWithValue("source", transfer.SourceId);
    audit.Parameters.AddWithValue("destination", transfer.DestinationId);
    audit.Parameters.AddWithValue("amount", transfer.Amount);
    audit.Parameters.AddWithValue("at", transfer.CreatedAt);
    await audit.ExecuteNonQueryAsync();
}

internal sealed record BackgroundAccount(Guid Id, int TenantId, Guid OwnerId, decimal Balance);

internal sealed record BackgroundTransfer(
    string IdempotencyKey, Guid TransferId, int TenantId, Guid SourceId, Guid DestinationId,
    decimal Amount, decimal SourceBalanceAfter, decimal DestinationBalanceAfter, DateTimeOffset CreatedAt);

/// <summary>
/// Reproducible background data (same seed, same rows). Accounts per owner and transfers per account follow a Pareto tail
/// (many small owners, a few with dozens of accounts; many quiet accounts, a few with hundreds of transfers). Balances are
/// kept consistent: the accounts are inserted with the balance left after all their past transfers.
/// </summary>
internal sealed class BackgroundData
{
    public static readonly BackgroundData Empty = new([], [], 0);

    private static readonly DateTimeOffset Base = new(2026, 12, 1, 0, 0, 0, TimeSpan.Zero);

    public IReadOnlyList<BackgroundAccount> Accounts { get; }
    public IReadOnlyList<BackgroundTransfer> Transfers { get; }
    public int OwnerCount { get; }

    private BackgroundData(IReadOnlyList<BackgroundAccount> accounts, IReadOnlyList<BackgroundTransfer> transfers, int ownerCount)
    {
        Accounts = accounts;
        Transfers = transfers;
        OwnerCount = ownerCount;
    }

    public static BackgroundData Generate(int seed, int minAccounts, int minTransfers)
    {
        var rng = new Random(seed);
        var opening = new List<(Guid Id, int Tenant, Guid Owner, decimal Balance)>();
        var owners = 0;

        while (opening.Count < minAccounts)
        {
            owners++;
            var owner = DeterministicId(seed, "owner", owners);
            var tenant = rng.NextDouble() < 0.8 ? 1 : 2;
            var count = Pareto(rng, alpha: 1.4, cap: 25);
            for (var a = 0; a < count && opening.Count < minAccounts; a++)
                opening.Add((DeterministicId(seed, "account", opening.Count + 1), tenant, owner,
                    10_000m * Pareto(rng, alpha: 1.1, cap: 500)));
        }

        var balances = opening.Select(x => x.Balance).ToArray();
        var byTenant = Enumerable.Range(0, opening.Count).GroupBy(i => opening[i].Tenant)
            .ToDictionary(g => g.Key, g => g.ToArray());
        var transfers = new List<BackgroundTransfer>();

        // Passes over all accounts until there are enough rows; each pass draws a heavy-tailed number of transfers per account.
        for (var pass = 0; transfers.Count < minTransfers && pass < 50; pass++)
        {
            for (var i = 0; i < opening.Count; i++)
            {
                var pool = byTenant[opening[i].Tenant];
                if (pool.Length < 2) continue;

                var count = Pareto(rng, alpha: 1.2, cap: 200) - 1;
                for (var t = 0; t < count; t++)
                {
                    var j = pool[rng.Next(pool.Length)];
                    if (j == i) continue;

                    var amount = Math.Min(balances[i] / 2, Math.Round((decimal)(10.0 * Pareto(rng, alpha: 1.5, cap: 5000)), 2));
                    if (amount <= 0) continue;

                    balances[i] -= amount;
                    balances[j] += amount;
                    var n = transfers.Count + 1;
                    transfers.Add(new BackgroundTransfer(
                        $"run5-seed-{seed}-{n:D8}", DeterministicId(seed, "transfer", n), opening[i].Tenant,
                        opening[i].Id, opening[j].Id, amount, balances[i], balances[j],
                        Base.AddSeconds(-rng.Next(0, 30 * 24 * 3600))));
                }
            }
        }

        // Pareto(1.2) has mean ~ 5 but most accounts draw 1, so top up if the passes above fell short.
        while (transfers.Count < minTransfers)
        {
            var pool = byTenant[1];
            var i = pool[rng.Next(pool.Length)];
            var j = pool[rng.Next(pool.Length)];
            if (i == j) continue;
            var amount = Math.Min(balances[i] / 2, Math.Round((decimal)(10.0 * Pareto(rng, alpha: 1.5, cap: 5000)), 2));
            if (amount <= 0) continue;
            balances[i] -= amount;
            balances[j] += amount;
            var n = transfers.Count + 1;
            transfers.Add(new BackgroundTransfer(
                $"run5-seed-{seed}-{n:D8}", DeterministicId(seed, "transfer", n), 1, opening[i].Id, opening[j].Id, amount,
                balances[i], balances[j], Base.AddSeconds(-rng.Next(0, 30 * 24 * 3600))));
        }

        var accounts = opening.Select((x, k) => new BackgroundAccount(x.Id, x.Tenant, x.Owner, balances[k])).ToArray();
        return new BackgroundData(accounts, transfers, owners);
    }

    /// <summary>Pareto sample with minimum 1, tail index alpha, capped; always at least 1.</summary>
    private static int Pareto(Random rng, double alpha, int cap) =>
        (int)Math.Min(cap, Math.Floor(1.0 / Math.Pow(1.0 - rng.NextDouble(), 1.0 / alpha)));

    private static Guid DeterministicId(int seed, string kind, int index) =>
        new(System.Security.Cryptography.SHA256.HashData(
            System.Text.Encoding.UTF8.GetBytes($"run5-seed:{seed}:{kind}:{index}"))[..16]);
}
