using System;
using System.Collections.Generic;
using System.Linq;
using System.Threading.Tasks;
using CoffeeBeanery.Database;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;

var connectionString =
    Environment.GetEnvironmentVariable("BankingConnectionString")
    ?? Environment.GetEnvironmentVariable("COFFEEBEANERY_CONNECTION")
    ?? Environment.GetEnvironmentVariable("ConnectionStrings__BankingConnectionString")
    ?? throw new InvalidOperationException(
        "Connection string is not configured. Set " +
        "BankingConnectionString, COFFEEBEANERY_CONNECTION, " +
        "or ConnectionStrings__BankingConnectionString.");

var options = new DbContextOptionsBuilder<BankingEntityContext>()
    .UseNpgsql(connectionString)
    .ConfigureWarnings(warnings =>
        warnings.Ignore(RelationalEventId.PendingModelChangesWarning))
    .Options;

await using var db = new BankingEntityContext(options);

// The database service owns schema initialization and benchmark fixture seeding.
// Migrations are applied from the application so the container does not depend
// on dotnet-ef being available at runtime.
await db.Database.MigrateAsync();

var customerCount = GetInt("COFFEEBEANERY_CUSTOMERS", 1000);
var relationshipsPerCustomer = GetInt(
    "COFFEEBEANERY_RELATIONSHIPS_PER_CUSTOMER", 4);
var contractsPerRelationship = GetInt(
    "COFFEEBEANERY_CONTRACTS_PER_RELATIONSHIP", 3);
var transactionsPerContract = GetInt(
    "COFFEEBEANERY_TRANSACTIONS_PER_CONTRACT", 4);

// COFFEEBEANERY_SEED (default 20261202) draws a random, heavy-tailed number of relationships per customer, contracts per
// relationship and transactions per contract (the *_PER_* variables become upper bounds), with at least 1000 rows per
// entity. COFFEEBEANERY_SEED=0 restores the old uniform fixture (exactly N children for every parent).
// Fixtures below 1000 customers (CI smoke test, small agent runs) are too small for that floor and are always uniform.
var seed = ReadSeed();
if (seed is not null && customerCount < SeedPlan.MinRows)
    Console.WriteLine(
        $"COFFEEBEANERY_CUSTOMERS={customerCount} is below {SeedPlan.MinRows}: " +
        $"using the uniform fixture and ignoring seed {seed}.");
var plan = SeedPlan.Create(
    customerCount, seed, relationshipsPerCustomer, contractsPerRelationship, transactionsPerContract);
var expectedRelationships = plan.Relationships;
var expectedContracts = plan.Contracts;
var expectedTransactions = plan.Transactions;

var existingCounts = await GetCountsAsync(db);

if (existingCounts.Customers == customerCount &&
    existingCounts.Relationships == expectedRelationships &&
    existingCounts.Contracts == expectedContracts &&
    existingCounts.Transactions == expectedTransactions)
{
    await ValidateBenchmarkFixtureAsync(db, plan);

    Console.WriteLine(
        $"Database already contains the exact benchmark fixture: " +
        $"{customerCount:N0} customers, " +
        $"{expectedRelationships:N0} relationships, " +
        $"{expectedContracts:N0} contracts, " +
        $"{expectedTransactions:N0} transactions.");

    Console.WriteLine("Customer 1 is the deterministic benchmark target.");
    return;
}

if (existingCounts.Customers != 0 ||
    existingCounts.Relationships != 0 ||
    existingCounts.Contracts != 0 ||
    existingCounts.Transactions != 0)
{
    throw new InvalidOperationException(
        "Database contains a partial or incompatible benchmark fixture. " +
        $"Found customers={existingCounts.Customers:N0}, " +
        $"relationships={existingCounts.Relationships:N0}, " +
        $"contracts={existingCounts.Contracts:N0}, " +
        $"transactions={existingCounts.Transactions:N0}; " +
        $"expected customers={customerCount:N0}, " +
        $"relationships={expectedRelationships:N0}, " +
        $"contracts={expectedContracts:N0}, " +
        $"transactions={expectedTransactions:N0}.");
}

Console.WriteLine(
    $"Seeding {customerCount:N0} customers, " +
    $"{expectedRelationships:N0} relationships, " +
    $"{expectedContracts:N0} contracts and " +
    $"{expectedTransactions:N0} transactions...");

await using var transaction = await db.Database.BeginTransactionAsync();

var customers = new List<Customer>(customerCount);

for (var i = 1; i <= customerCount; i++)
{
    customers.Add(new Customer
    {
        Id = i,
        CustomerKey = DeterministicGuid("customer", i),
        FirstName = $"Customer{i}",
        LastName = "Benchmark",
        FullName = $"Customer {i} Benchmark",
        CustomerType = CustomerType.Person
    });
}

await db.Customer.AddRangeAsync(customers);
await db.SaveChangesAsync();

var relationshipId = 1;
var contractId = 1;
var transactionId = 1;
var accountId = 1;

var accounts = new List<Account>(expectedContracts);
var relationships =
    new List<CustomerBankingRelationship>(expectedRelationships);
var contracts = new List<Contract>(expectedContracts);
var transactions = new List<Transaction>(expectedTransactions);

for (var customerIndex = 1;
     customerIndex <= customerCount;
     customerIndex++)
{
    var customer = customers[customerIndex - 1];

    for (var r = 0; r < plan.RelationshipsOfCustomer[customerIndex - 1]; r++)
    {
        relationships.Add(new CustomerBankingRelationship
        {
            Id = relationshipId,
            CustomerBankingRelationshipKey =
                DeterministicGuid("relationship", relationshipId),
            CustomerId = customerIndex,
            CustomerKey = customer.CustomerKey
        });

        for (var c = 0; c < plan.ContractsOfRelationship[relationshipId - 1]; c++)
        {
            var account = new Account
            {
                Id = accountId,
                AccountKey = DeterministicGuid("account", accountId),
                AccountNumber = $"ACC-{accountId:D10}",
                AccountName = $"Benchmark Account {accountId}"
            };

            accounts.Add(account);

            var contract = new Contract
            {
                Id = contractId,
                ContractKey = DeterministicGuid("contract", contractId),
                ContractType = (ContractType)(contractId % 3),
                Amount = 1000m + contractId,
                AccountId = accountId,
                CustomerBankingRelationshipId = relationshipId
            };

            contracts.Add(contract);

            for (var t = 0; t < plan.TransactionsOfContract[contractId - 1]; t++)
            {
                transactions.Add(new Transaction
                {
                    Id = transactionId,
                    TransactionKey =
                        DeterministicGuid("transaction", transactionId),
                    Amount = 10m + t,
                    Balance = 1000m + contractId - t,
                    ContractId = contractId,
                    ContractKey = contract.ContractKey,
                    AccountId = accountId,
                    AccountKey = account.AccountKey
                });

                transactionId++;
            }

            contractId++;
            accountId++;
        }

        relationshipId++;
    }
}

await db.Account.AddRangeAsync(accounts);
await db.CustomerBankingRelationship.AddRangeAsync(relationships);
await db.Contract.AddRangeAsync(contracts);
await db.Transaction.AddRangeAsync(transactions);

await db.SaveChangesAsync();
await transaction.CommitAsync();

await SetSequenceAsync(db, "Banking", "Customer");
await SetSequenceAsync(db, "Banking", "CustomerBankingRelationship");
await SetSequenceAsync(db, "Lending", "Contract");
await SetSequenceAsync(db, "Lending", "Transaction");
await SetSequenceAsync(db, "Accounting", "Account");

await ValidateBenchmarkFixtureAsync(db, plan);

Console.WriteLine(
    $"Seeded: {customers.Count:N0} customers, " +
    $"{relationships.Count:N0} relationships, " +
    $"{contracts.Count:N0} contracts, " +
    $"{transactions.Count:N0} transactions.");

var (c1Relationships, c1Contracts, c1Transactions) = plan.ExpectedForCustomer(1);
Console.WriteLine(
    $"Benchmark graph for Customer 1: " +
    $"{c1Relationships} relationships -> {c1Contracts} contracts -> {c1Transactions} transactions.");

Console.WriteLine("Customer 1 is the deterministic benchmark target.");

static async Task<(int Customers, int Relationships, int Contracts, int Transactions)>
    GetCountsAsync(BankingEntityContext db)
{
    return (
        await db.Customer.CountAsync(),
        await db.CustomerBankingRelationship.CountAsync(),
        await db.Contract.CountAsync(),
        await db.Transaction.CountAsync());
}

static async Task ValidateBenchmarkFixtureAsync(
    BankingEntityContext db,
    SeedPlan plan)
{
    var (relationshipsPerCustomer, expectedContracts, expectedTransactions) = plan.ExpectedForCustomer(1);
    var customer = await db.Customer
        .SingleOrDefaultAsync(x => x.Id == 1);

    if (customer is null)
        throw new InvalidOperationException(
            "Benchmark fixture is missing Customer 1.");

    var relationshipCount =
        await db.CustomerBankingRelationship
            .CountAsync(x => x.CustomerId == customer.Id);

    if (relationshipCount != relationshipsPerCustomer)
    {
        throw new InvalidOperationException(
            $"Customer 1 has {relationshipCount} relationships; " +
            $"expected {relationshipsPerCustomer}.");
    }

    var relationshipIds =
        await db.CustomerBankingRelationship
            .Where(x => x.CustomerId == customer.Id)
            .Select(x => x.Id)
            .ToListAsync();

    var contractCount =
        await db.Contract
            .CountAsync(x =>
                relationshipIds.Contains(
                    (int)x.CustomerBankingRelationshipId!));

    if (contractCount != expectedContracts)
    {
        throw new InvalidOperationException(
            $"Customer 1 graph has {contractCount} contracts; " +
            $"expected {expectedContracts}.");
    }

    var contractIds =
        await db.Contract
            .Where(x =>
                relationshipIds.Contains(
                    (int)x.CustomerBankingRelationshipId!))
            .Select(x => x.Id)
            .ToListAsync();

    var transactionCount =
        await db.Transaction
            .CountAsync(x =>
                contractIds.Contains((int)x.ContractId!));

    if (transactionCount != expectedTransactions)
    {
        throw new InvalidOperationException(
            $"Customer 1 graph has {transactionCount} transactions; " +
            $"expected {expectedTransactions}.");
    }
}

static async Task SetSequenceAsync(
    BankingEntityContext db,
    string schema,
    string table)
{
    var sql = $"""
               SELECT setval(
                   pg_get_serial_sequence('"{schema}"."{table}"', 'Id'),
                   COALESCE(
                       (SELECT MAX("Id") FROM "{schema}"."{table}"),
                       1
                   ),
                   true
               );
               """;

    await db.Database.ExecuteSqlRawAsync(sql);
}

static int GetInt(string name, int fallback) =>
    int.TryParse(
        Environment.GetEnvironmentVariable(name),
        out var value) && value > 0
        ? value
        : fallback;

static Guid DeterministicGuid(string prefix, int value) =>
    GuidUtility.Create(
        GuidUtility.UrlNamespace,
        $"coffee-beanery/{prefix}/{value}");

static int? ReadSeed() =>
    Environment.GetEnvironmentVariable("COFFEEBEANERY_SEED") is { } text
        ? (int.TryParse(text, out var value) && value != 0 ? (int?)value : null)
        : (int?)20261202;

static class GuidUtility
{
    public static readonly Guid UrlNamespace =
        new("6ba7b811-9dad-11d1-80b4-00c04fd430c8");

    public static Guid Create(Guid namespaceId, string name)
    {
        var namespaceBytes = namespaceId.ToByteArray();

        SwapByteOrder(namespaceBytes);

        var nameBytes =
            System.Text.Encoding.UTF8.GetBytes(name);

        var data =
            new byte[namespaceBytes.Length + nameBytes.Length];

        Buffer.BlockCopy(
            namespaceBytes,
            0,
            data,
            0,
            namespaceBytes.Length);

        Buffer.BlockCopy(
            nameBytes,
            0,
            data,
            namespaceBytes.Length,
            nameBytes.Length);

        using var sha1 =
            System.Security.Cryptography.SHA1.Create();

        var hash = sha1.ComputeHash(data);

        var result = new byte[16];

        Array.Copy(hash, result, 16);

        result[6] =
            (byte)((result[6] & 0x0f) | 0x50);

        result[8] =
            (byte)((result[8] & 0x3f) | 0x80);

        SwapByteOrder(result);

        return new Guid(result);
    }

    private static void SwapByteOrder(byte[] guid)
    {
        (guid[0], guid[3]) = (guid[3], guid[0]);
        (guid[1], guid[2]) = (guid[2], guid[1]);
        (guid[4], guid[5]) = (guid[5], guid[4]);
        (guid[6], guid[7]) = (guid[7], guid[6]);
    }
}

/// <summary>
/// How many children every parent gets. Random mode (seed given) is heavy-tailed, so some customers have no
/// relationships and a few have many; every level is topped up to at least MinRows. A null seed, or fewer than MinRows
/// customers, gives the uniform fixture.
/// </summary>
sealed class SeedPlan
{
    public const int MinRows = 1000;
    public int[] RelationshipsOfCustomer { get; private init; } = [];
    public int[] ContractsOfRelationship { get; private init; } = [];
    public int[] TransactionsOfContract { get; private init; } = [];
    public int Relationships => ContractsOfRelationship.Length;
    public int Contracts => TransactionsOfContract.Length;
    public int Transactions { get; private init; }

    public static SeedPlan Create(int customers, int? seed, int maxRel, int maxContract, int maxTx)
    {
        if (seed is null || customers < MinRows)
        {
            var rels = Enumerable.Repeat(maxRel, customers).ToArray();
            var contracts = Enumerable.Repeat(maxContract, customers * maxRel).ToArray();
            var txs = Enumerable.Repeat(maxTx, customers * maxRel * maxContract).ToArray();
            return new SeedPlan
            {
                RelationshipsOfCustomer = rels, ContractsOfRelationship = contracts,
                TransactionsOfContract = txs, Transactions = txs.Sum()
            };
        }

        var rnd = new Random(seed.Value);
        // Customer 1 is the load-test target, so its graph is always the full bound; every other parent is random.
        var relCounts = Draw(rnd, customers, maxRel);
        relCounts[0] = maxRel;
        TopUp(rnd, relCounts, MinRows, maxRel);
        var contractCounts = Draw(rnd, relCounts.Sum(), maxContract);
        Array.Fill(contractCounts, maxContract, 0, maxRel);
        TopUp(rnd, contractCounts, MinRows, maxContract);
        var txCounts = Draw(rnd, contractCounts.Sum(), maxTx);
        Array.Fill(txCounts, maxTx, 0, maxRel * maxContract);
        TopUp(rnd, txCounts, MinRows, maxTx);
        return new SeedPlan
        {
            RelationshipsOfCustomer = relCounts,
            ContractsOfRelationship = contractCounts,
            TransactionsOfContract = txCounts,
            Transactions = txCounts.Sum()
        };
    }

    // The three arrays above are indexed by parent. The child arrays are consumed in parent order, so a parent's
    // children are contiguous: customer i owns relationships [start, start + count).
    public (int Relationships, int Contracts, int Transactions) ExpectedForCustomer(int customerId)
    {
        var relStart = RelationshipsOfCustomer.Take(customerId - 1).Sum();
        var relCount = RelationshipsOfCustomer[customerId - 1];
        var contractStart = ContractsOfRelationship.Take(relStart).Sum();
        var contractCount = ContractsOfRelationship.Skip(relStart).Take(relCount).Sum();
        var txCount = TransactionsOfContract.Skip(contractStart).Take(contractCount).Sum();
        return (relCount, contractCount, txCount);
    }

    private static int[] Draw(Random rnd, int parents, int max)
    {
        var counts = new int[parents];
        for (var i = 0; i < parents; i++)
        {
            var n = 0;
            while (n < max && rnd.NextDouble() < 0.62) n++;   // P(k) shrinks geometrically: heavy tail up to max
            counts[i] = n;
        }
        return counts;
    }

    // Adds children to random parents (capped at max) until the level holds at least `min` rows in total.
    private static void TopUp(Random rnd, int[] counts, int min, int max)
    {
        var total = counts.Sum();
        while (total < min)
        {
            var i = rnd.Next(counts.Length);
            if (counts[i] >= max) continue;
            counts[i]++; total++;
        }
    }
}
