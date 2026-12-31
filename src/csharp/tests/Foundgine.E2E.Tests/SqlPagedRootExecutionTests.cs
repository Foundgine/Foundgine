using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Storage.Sql;
using Foundgine.Providers.Storage.Sql.Security;
using Microsoft.Data.Sqlite;
using Xunit;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.E2E.Tests;

/// <summary>
/// Pages run against a database with uneven data. The expected roots and row counts are worked out here from the
/// data, not from the SQL. Mirrors SqlPagedRootExecutionTest.java, with the same data.
/// </summary>
public sealed class SqlPagedRootExecutionTests
{
    // Entities: 1 customer, 2 order, 3 item (of an order), 4 note (of a customer), 5 profile (one per customer).
    // Relationship n leads to entity n + 1.
    private static readonly Metadata Model = new();
    private static readonly AuthorizationPredicate Tenant = AuthorizationPredicate.Equal(
        AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("row"), "TenantId"),
        AuthorizationPredicate.Member(AuthorizationPredicate.ContextParameter("context"), "TenantId"));

    private sealed record Row(int Id, int Tenant, int Parent, string Status);

    private readonly Dictionary<int, List<Row>> _data = new();

    private sealed record Shape(string Name, int[] Children, bool Nested);

    private static readonly Shape[] Shapes =
    [
        new("one collection", [2], false),
        new("nested collection", [2], true),
        new("two collections", [2, 4], true),
        new("to-one child", [5], false),
        new("to-one beside a collection", [5, 2], false)
    ];

    private enum Sort { Key, StatusDesc, OrderCountDesc }

    [Fact]
    public async Task Walking_the_pages_returns_every_root_once_with_all_its_rows()
    {
        for (var seed = 1; seed <= 4; seed++)
        {
            await using var connection = new SqliteConnection("Data Source=:memory:");
            await connection.OpenAsync();
            await SeedAsync(connection, seed);
            foreach (var shape in Shapes)
            foreach (var optional in new[] { false, true })
            foreach (var sort in Enum.GetValues<Sort>())
            {
                var expected = Expected(shape, optional, sort);
                foreach (var size in new[] { 1, 2, 3, 7, 100 })
                    await WalkAsync(connection, shape, optional, sort, size, expected);
                foreach (var offset in new[] { 0, 2, 50 })
                    await SkipAsync(connection, shape, optional, sort, offset, expected);
            }
        }
    }

    [Fact]
    public void A_page_with_a_collection_cannot_be_sorted_by_a_related_field()
    {
        var order = new[] { new SemanticOrderTerm(new FieldId(53), SemanticSortDirection.Asc, [new RelationshipId(4)]) };
        Assert.Throws<NotSupportedException>(() => Compile(Shapes[4], false, order, 2));
    }

    [Fact]
    public async Task The_row_cap_refuses_an_oversized_result_but_not_the_lookahead_root()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        await SeedAsync(connection, 1);
        var plan = Compile(Shapes[2], true, [], 3);
        var rows = (await RunAsync(connection, plan, 3)).Rows.Count;
        var context = new ExecutionContext(new Dictionary<string, object?>
        {
            ["context.TenantId"] = 7,
            [ExecutionContextKeys.PaginationLimit] = 3
        });

        var capped = await new SqlExecutionProvider(connection, maxRows: rows).ExecuteAsync(plan, context);
        Assert.Equal(rows, capped.Rows.Count);
        Assert.True(capped.PageInfo!.HasNextPage);

        var failure = await Assert.ThrowsAsync<InvalidOperationException>(
            () => new SqlExecutionProvider(connection, maxRows: rows - 1).ExecuteAsync(plan, context));
        Assert.Contains("sql.rows.limit", failure.Message);
    }

    [Fact]
    public async Task The_row_cap_also_applies_to_an_unpaged_query()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        await SeedAsync(connection, 1);
        var plan = Compile(Shapes[2], true, [], null);
        var context = new ExecutionContext(new Dictionary<string, object?> { ["context.TenantId"] = 7 });
        var rows = (await new SqlExecutionProvider(connection).ExecuteAsync(plan, context)).Rows.Count;
        Assert.True(rows > 1);

        var atCap = await new SqlExecutionProvider(connection, maxRows: rows).ExecuteAsync(plan, context);
        Assert.Equal(rows, atCap.Rows.Count);
        Assert.Null(atCap.PageInfo);

        var failure = await Assert.ThrowsAsync<InvalidOperationException>(
            () => new SqlExecutionProvider(connection, maxRows: rows - 1).ExecuteAsync(plan, context));
        Assert.Contains("sql.rows.limit", failure.Message);
    }

    [Fact]
    public async Task An_offset_without_a_limit_skips_roots()
    {
        await using var connection = new SqliteConnection("Data Source=:memory:");
        await connection.OpenAsync();
        await SeedAsync(connection, 1);
        var plan = Compile(Shapes[0], false, [new(new FieldId(11), SemanticSortDirection.Asc)], null, 2);
        Assert.DoesNotContain("LIMIT -1", plan.CommandText, StringComparison.Ordinal);
        AssertInspectable(plan);
        var context = new ExecutionContext(new Dictionary<string, object?>
        {
            ["context.TenantId"] = 7,
            [ExecutionContextKeys.PaginationOffset] = 2
        });
        var result = await new SqlExecutionProvider(connection).ExecuteAsync(plan, context);
        Assert.Equal(
            Text(Expected(Shapes[0], false, Sort.Key).Skip(2)),
            Text(Roots(result).OrderBy(x => x.Root)));
    }

    private static async Task WalkAsync(SqliteConnection connection, Shape shape, bool optional, Sort sort, int size,
        List<(int Root, int Rows)> expected)
    {
        var seen = new List<(int Root, int Rows)>();
        string? after = null;
        for (var page = 0; page <= expected.Count; page++)
        {
            var plan = Compile(shape, optional, Order(sort), size, after: after);
            if (after is null) AssertInspectable(plan);
            var result = await RunAsync(connection, plan, size);
            var roots = Roots(result);
            Assert.True(roots.Count <= size);
            seen.AddRange(roots);
            Assert.Equal(seen.Count < expected.Count, result.PageInfo!.HasNextPage);
            if (!result.PageInfo.HasNextPage) break;
            after = result.PageInfo.EndCursor;
        }

        // Order and row counts together; a repeated or missing root shows here.
        Assert.Equal(Text(expected), Text(seen));
    }

    private static async Task SkipAsync(SqliteConnection connection, Shape shape, bool optional, Sort sort, int offset,
        List<(int Root, int Rows)> expected)
    {
        // An offset page has no key added to its sort, so the caller has to ask for a total one.
        var order = Order(sort).Append(new SemanticOrderTerm(new FieldId(11), SemanticSortDirection.Asc)).ToArray();
        var plan = Compile(shape, optional, order, 3, offset);
        AssertInspectable(plan);
        var roots = Roots(await RunAsync(connection, plan, 3, offset));
        Assert.Equal(
            Text(expected.Skip(offset).Take(3).OrderBy(x => x.Root)),
            Text(roots.OrderBy(x => x.Root)));
    }

    private static string Text(IEnumerable<(int Root, int Rows)> roots) => string.Join(" ", roots);

    private static void AssertInspectable(SqlPlan plan) =>
        Assert.Null(new SqlAccessInspector(Model, SqlAccessDialect.Sqlite).Inspect(plan).Reason);

    // Root id and number of rows, in the order the roots arrive.
    private static List<(int Root, int Rows)> Roots(ExecutionResult result)
    {
        var roots = new List<(int Root, int Rows)>();
        foreach (var row in result.Rows)
        {
            var id = Convert.ToInt32(row.Values["__fg_1_Id"]);
            if (roots.Count > 0 && roots[^1].Root == id) roots[^1] = (id, roots[^1].Rows + 1);
            else roots.Add((id, 1));
        }

        return roots;
    }

    private static async Task<ExecutionResult> RunAsync(SqliteConnection connection, SqlPlan plan, int limit,
        int? offset = null)
    {
        var values = new Dictionary<string, object?>
        {
            ["context.TenantId"] = 7,
            [ExecutionContextKeys.PaginationLimit] = limit
        };
        if (offset is not null) values[ExecutionContextKeys.PaginationOffset] = offset.Value;
        return await new SqlExecutionProvider(connection).ExecuteAsync(plan, new ExecutionContext(values));
    }

    private static SemanticOrderTerm[] Order(Sort sort) => sort switch
    {
        Sort.StatusDesc => [new(new FieldId(13), SemanticSortDirection.Desc)],
        Sort.OrderCountDesc =>
        [
            new(new FieldId(21), SemanticSortDirection.Desc, [new RelationshipId(1)], SemanticOrderAggregate.Count)
        ],
        _ => []
    };

    private static SqlPlan Compile(Shape shape, bool optional, SemanticOrderTerm[] order, int? limit,
        int? offset = null, string? after = null)
    {
        var options = new SemanticQueryOptions(null, order, limit, offset, after)
        {
            RelatedAuthorization =
            [
                new RelatedRowAuthorization(new RelationshipId(1), Tenant),
                new RelatedRowAuthorization(new RelationshipId(4), Tenant)
            ]
        };
        var children = new List<ExecutionIRNode>();
        var id = 2;
        foreach (var entity in shape.Children)
        {
            ExecutionIRNode[] nested = shape.Nested && entity == 2 ? [Node(9, 3, 2, [])] : [];
            children.Add(Node(id++, entity, entity - 1, nested));
        }

        var ir = new ExecutionIR(Node(1, 1, null, children, options), [],
            new SemanticPlanAuthorizationBinding("test-contract", "test-authorization"));
        var compilerOptions = new SqlCompilerOptions { OptionalChildRelationships = optional };
        return new SqlCompiler(Model, compilerOptions).Compile(ir);
    }

    private static ExecutionIRNode Node(int id, int entity, int? relationship, IReadOnlyList<ExecutionIRNode> children,
        SemanticQueryOptions? options = null) =>
        new(id, relationship is null ? ExecutionOperation.Scan : ExecutionOperation.Traverse, new EntityId((ulong)(entity)),
            [new FieldId((ulong)(entity * 10 + 1))], relationship is null ? null : new RelationshipId((ulong)(relationship.Value)), null,
            children, options, Tenant);

    // What a caller in tenant 7 should get: root id and number of joined rows, in page order.
    private List<(int Root, int Rows)> Expected(Shape shape, bool optional, Sort sort)
    {
        var roots = new List<(Row Customer, int Rows)>();
        foreach (var customer in _data[1].Where(x => x.Tenant == 7))
        {
            var count = 1;
            foreach (var entity in shape.Children)
            {
                var matches = 0;
                foreach (var child in Visible(entity, customer.Id))
                {
                    var below = 1;
                    if (shape.Nested && entity == 2)
                    {
                        below = Visible(3, child.Id).Count;
                        if (optional) below = Math.Max(below, 1);
                    }

                    matches += below;
                }

                count *= optional ? Math.Max(matches, 1) : matches;
            }

            if (count > 0) roots.Add((customer, count));
        }

        var ordered = sort switch
        {
            Sort.StatusDesc => roots.OrderByDescending(x => x.Customer.Status, StringComparer.Ordinal)
                .ThenBy(x => x.Customer.Id),
            Sort.OrderCountDesc => roots.OrderByDescending(x => Visible(2, x.Customer.Id).Count)
                .ThenBy(x => x.Customer.Id),
            _ => roots.OrderBy(x => x.Customer.Id)
        };
        return ordered.Select(x => (x.Customer.Id, x.Rows)).ToList();
    }

    private List<Row> Visible(int entity, int parent) =>
        _data[entity].Where(x => x.Parent == parent && x.Tenant == 7).ToList();

    private async Task SeedAsync(SqliteConnection connection, int seed)
    {
        var random = new JavaRandom(seed);
        int TenantOf() => random.Next(4) == 0 ? 8 : 7;
        _data.Clear();
        for (var entity = 1; entity <= 5; entity++) _data[entity] = [];
        for (var customer = 1; customer <= 25; customer++)
        {
            var tenant = TenantOf();
            _data[1].Add(new Row(customer, tenant, 0, "abc".Substring(random.Next(3), 1)));
            if (random.Next(5) > 0) _data[5].Add(new Row(customer, TenantOf(), customer, "p"));
            for (var i = random.Next(4); i > 0; i--)
            {
                var order = _data[2].Count + 1;
                _data[2].Add(new Row(order, TenantOf(), customer, "o"));
                for (var j = random.Next(3); j > 0; j--)
                    _data[3].Add(new Row(_data[3].Count + 1, TenantOf(), order, "i"));
            }

            for (var i = random.Next(3); i > 0; i--)
                _data[4].Add(new Row(_data[4].Count + 1, TenantOf(), customer, "n"));
        }

        await using var command = connection.CreateCommand();
        var tables = new[] { "customer", "orders", "item", "note", "profile" };
        var sql = new System.Text.StringBuilder(
            "CREATE TABLE customer (id INTEGER PRIMARY KEY, tenant_id INTEGER, parent_id INTEGER, status TEXT, profile_id INTEGER);");
        foreach (var table in tables.Skip(1))
            sql.Append($"CREATE TABLE {table} (id INTEGER PRIMARY KEY, tenant_id INTEGER, parent_id INTEGER, status TEXT);");
        for (var entity = 1; entity <= 5; entity++)
            foreach (var row in _data[entity])
                sql.Append($"INSERT INTO {tables[entity - 1]} VALUES ({row.Id}, {row.Tenant}, {row.Parent}, '{row.Status}'")
                    .Append(entity == 1 ? $", {row.Id});" : ");");
        command.CommandText = sql.ToString();
        await command.ExecuteNonQueryAsync();
    }

    /// <summary>java.util.Random's generator, so both languages test the same data.</summary>
    private sealed class JavaRandom(long seed)
    {
        private long _seed = (seed ^ 0x5DEECE66DL) & ((1L << 48) - 1);

        private int Bits(int bits)
        {
            _seed = unchecked(_seed * 0x5DEECE66DL + 0xBL) & ((1L << 48) - 1);
            return (int)(_seed >> (48 - bits));
        }

        public int Next(int bound)
        {
            var r = Bits(31);
            var m = bound - 1;
            if ((bound & m) == 0) return (int)((bound * (long)r) >> 31);
            for (var u = r; unchecked(u - (r = u % bound) + m) < 0; u = Bits(31)) { }
            return r;
        }
    }

    private sealed class Metadata : IMetadataProvider
    {
        private static readonly string[] Tables = ["customer", "orders", "item", "note", "profile"];

        // Columns 1 id, 2 tenant, 3 status, 4 parent, 5 the customer's profile.
        public EntityMetadata GetEntity(EntityId id)
        {
            var number = Enumerable.Range(1, 5).First(x => new EntityId((ulong)(x)) == id);
            string[] stored = ["id", "tenant_id", "status", "parent_id", "profile_id"];
            var columns = new List<ColumnMetadata>();
            var fields = new List<FieldMetadata>();
            for (var i = 1; i <= (number == 1 ? 5 : 4); i++)
            {
                var name = i == 1 ? "Id" : i == 2 ? "TenantId" : stored[i - 1];
                columns.Add(new ColumnMetadata(new ColumnId((ulong)(number * 10 + i)), name, stored[i - 1]));
                fields.Add(new FieldMetadata(new FieldId((ulong)(number * 10 + i)), name, i == 3 ? typeof(string) : typeof(int),
                    new ColumnReference(id, new ColumnId((ulong)(number * 10 + i)))));
            }

            return new EntityMetadata(id, Tables[number - 1], columns, Tables[number - 1], fields,
                new ColumnReference(id, new ColumnId((ulong)(number * 10 + 1))));
        }

        public RelationshipMetadata GetRelationship(RelationshipId id)
        {
            // 1 customer.orders, 2 order.items, 3 customer.notes, 4 customer.profile
            var number = Enumerable.Range(1, 4).First(x => new RelationshipId((ulong)(x)) == id);
            var source = number == 2 ? 2 : 1;
            var target = number + 1;
            return new RelationshipMetadata(id, new EntityId((ulong)(source)), new EntityId((ulong)(target)), "R" + number,
                new ColumnReference(new EntityId((ulong)(source)), new ColumnId((ulong)(number == 4 ? 15 : source * 10 + 1))),
                new ColumnReference(new EntityId((ulong)(target)), new ColumnId((ulong)(target * 10 + (number == 4 ? 1 : 4)))),
                number != 4);
        }

        public ModelMetadata GetModel(ModelId id) => throw new NotSupportedException();
        public ConnectionMetadata GetConnection(ConnectionId id) => throw new NotSupportedException();
        public ConversionMetadata? FindConversion(Type source, Type target) => null;
        public AuthorizationMetadata GetAuthorization(AuthorizationId id) => throw new NotSupportedException();
    }
}
