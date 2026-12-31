using System.Text.Json;
using System.Text.RegularExpressions;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Query;
using Foundgine.Providers.Storage.Sql;
using Foundgine.Providers.Storage.Sql.Query;
using Foundgine.Providers.Storage.Sql.Security;
using Xunit;

namespace Foundgine.Security.Tests.Security;

/// <summary>
/// The SQL access inspector against shared command texts, against what the compiler writes, and against every
/// single-token change of what the compiler writes.
/// </summary>
public sealed class SqlAccessInspectorTests
{
    private static readonly JsonElement Vectors = Load();
    private static readonly Metadata Model = new();

    public static TheoryData<string> Cases()
    {
        var data = new TheoryData<string>();
        foreach (var item in Vectors.GetProperty("cases").EnumerateArray())
            data.Add(item.GetProperty("name").GetString()!);
        return data;
    }

    [Theory]
    [MemberData(nameof(Cases))]
    public void A_command_text_gets_the_shared_verdict(string name)
    {
        var item = Vectors.GetProperty("cases").EnumerateArray()
            .First(x => x.GetProperty("name").GetString() == name);
        var columns = item.GetProperty("columns").EnumerateArray().Select(x => new SqlColumnBinding(
            x.GetProperty("result").GetString()!, new EntityId(x.GetProperty("entity").GetUInt64()),
            new FieldId(x.GetProperty("field").GetUInt64()), x.GetProperty("column").GetString()!,
            x.GetProperty("node").GetInt32(),
            x.TryGetProperty("cursor", out var k) && k.GetBoolean())).ToArray();
        var parameters = item.GetProperty("parameters").EnumerateArray().Select(x => new SqlParameterBinding(
            x.GetProperty("name").GetString()!,
            !x.TryGetProperty("value", out var v) ? null
            : v.ValueKind == JsonValueKind.Number ? v.GetInt32() : v.GetString(),
            ContextPath: x.TryGetProperty("context", out var c) ? c.GetString() : null)).ToArray();
        var dialect = item.GetProperty("dialect").GetString() == "sqlite"
            ? SqlAccessDialect.Sqlite
            : SqlAccessDialect.Postgres;
        var plan = new SqlPlan(item.GetProperty("sql").GetString()!, columns, parameters);
        var gate = Gate(dialect, item.GetProperty("optional").GetBoolean());

        var expected = item.GetProperty("expected").GetString()!;
        Assert.Equal(expected, Verdict(gate, ExecutionManifest.From(Read(item.GetProperty("authority").GetString()!)), plan));
    }

    // The page values the runtime puts in the context for this authority.
    private static Foundgine.Core.Execution.ExecutionContext Page(ExecutionManifest manifest)
    {
        var root = manifest.Nodes.Single(x => x.ParentId is null);
        var values = new Dictionary<string, object?> { ["context.TenantId"] = 7 };
        if (root.Limit is { } limit) values[ExecutionContextKeys.PaginationLimit] = limit;
        if (root.Offset is { } offset) values[ExecutionContextKeys.PaginationOffset] = offset;
        return new Foundgine.Core.Execution.ExecutionContext(values);
    }

    public static TheoryData<string> CompiledShapes()
    {
        var data = new TheoryData<string>();
        foreach (var shape in new[]
                 {
                     "plain", "optional", "page", "offset", "sorted", "in", "null", "not-null", "or", "rule-or", "rule-not",
                     "comparisons", "single-table",
                     // Related rows: each is read by a subquery.
                     "some", "none", "all", "count", "count-where", "min", "max", "any-of", "has-orders", "no-orders",
                     "order-count", "order-max",
                     // First pages that return hidden values to build the cursor.
                     "hidden-cursor", "top-count", "top-max", "top-hidden-key"
                 })
            data.Add(shape);
        return data;
    }

    [Theory]
    [MemberData(nameof(CompiledShapes))]
    public void What_the_compiler_writes_is_approved(string shape)
    {
        var (ir, plan) = Compile(shape);

        foreach (var dialect in new[] { SqlAccessDialect.Postgres, SqlAccessDialect.Sqlite })
        {
            var gate = Gate(dialect, shape == "optional");
            var approval = gate.Approve("test", ExecutionManifest.From(ir), plan,
                Page(ExecutionManifest.From(ir)));
            gate.EnsureApproved(approval, ExecutionManifest.From(ir), plan, Page(ExecutionManifest.From(ir)));
        }
    }

    [Theory]
    [MemberData(nameof(CompiledShapes))]
    public void No_single_token_change_is_approved(string shape)
    {
        var (ir, plan) = Compile(shape);
        var manifest = ExecutionManifest.From(ir);
        var gate = Gate(SqlAccessDialect.Postgres, shape == "optional");
        var tokens = Regex.Matches(plan.CommandText, "\"[^\"]*\"|@\\w+|[A-Z]+|<>|>=|<=|\\S")
            .Select(x => x.Value).ToArray();
        var replacements = tokens.Concat(["AND", "OR", "NOT", "=", "<>", ">", "LEFT", "INNER", "ASC", "DESC"])
            .Distinct().ToArray();
        var survivors = new List<string>();
        var tried = 0;

        // Below a paged root only the children's rules are left in WHERE, so writing it as AND moves them into the
        // inner join's ON clause, which reads the same rows.
        var equivalent = plan.CommandText.Contains("FROM (SELECT", StringComparison.Ordinal)
            ? Array.IndexOf(tokens, "WHERE", Array.LastIndexOf(tokens, "JOIN"))
            : -1;

        for (var i = 0; i < tokens.Length; i++)
        foreach (var replacement in replacements.Append(null))
        {
            if (replacement == tokens[i] || (i == equivalent && replacement == "AND")) continue;
            var changed = tokens.ToList<string?>();
            changed[i] = replacement;
            var text = string.Join(" ", changed.Where(x => x is not null));
            tried++;
            var mutant = new SqlPlan(text, plan.Columns, plan.EffectiveParameters, plan.Pagination,
                plan.Authorization);
            if (Verdict(gate, manifest, mutant) == "approved") survivors.Add(text);
        }

        Assert.True(tried > 100);
        Assert.Equal("", string.Join("\n", survivors));
    }

    [Theory]
    [InlineData("hidden-cursor")]
    [InlineData("top-count")]
    [InlineData("top-max")]
    public void A_cursor_value_needs_the_host_to_allow_it(string shape)
    {
        var (ir, plan) = Compile(shape);

        Assert.Equal("access.output.unauthorized",
            Verdict(Gate(SqlAccessDialect.Postgres, false, cursor: false), ExecutionManifest.From(ir), plan));
    }

    [Theory]
    [InlineData("page")]
    [InlineData("hidden-cursor")]
    [InlineData("top-count")]
    [InlineData("top-max")]
    [InlineData("top-hidden-key")]
    public void A_page_compiles_when_the_plan_requires_invariants(string shape)
    {
        var ir = Read(shape);

        new SqlCompiler(Model).Compile(new ExecutionIR(ir.Root,
            [Foundgine.Core.Semantic.Security.SecurityInvariantIds.ParameterizedValues], ir.AuthorizationBinding));
    }

    // Only the returned copy of the sort loses its row rule; ORDER BY keeps it.
    [Fact]
    public void A_cursor_aggregate_must_keep_its_row_rule()
    {
        var (ir, plan) = Compile("top-count");
        var rule = Regex.Match(plan.CommandText, "( AND \\(+\"a1_agg\"\\.\"tenant_id\" = @\\w+\\)+)\\) AS ");
        Assert.True(rule.Success);
        var forged = new SqlPlan(plan.CommandText.Remove(rule.Groups[1].Index, rule.Groups[1].Length),
            plan.Columns, plan.EffectiveParameters, plan.Pagination);

        Assert.Equal("access.output.unauthorized",
            Verdict(Gate(SqlAccessDialect.Postgres, false), ExecutionManifest.From(ir), forged));
    }

    [Theory]
    [InlineData("top-count")]
    [InlineData("offset")]
    public void A_column_marked_as_a_cursor_must_be_a_sort_of_a_first_page(string shape)
    {
        var (ir, plan) = Compile(shape);
        var forged = new SqlPlan(
            plan.CommandText.Replace(" FROM (SELECT", ", \"t1\".\"status\" AS \"__fg_cursor_x\" FROM (SELECT"),
            [..plan.Columns, new SqlColumnBinding("__fg_cursor_x", new EntityId(1), new FieldId(13), "status", 1,
                IsCursor: true)],
            plan.EffectiveParameters, plan.Pagination);

        Assert.Equal("access.output.unauthorized",
            Verdict(Gate(SqlAccessDialect.Postgres, false), ExecutionManifest.From(ir), forged));
    }

    [Fact]
    public void Changing_what_goes_into_the_cursor_ends_the_approval()
    {
        var (ir, plan) = Compile("top-count");
        var manifest = ExecutionManifest.From(ir);
        var gate = Gate(SqlAccessDialect.Postgres, false);
        var approval = gate.Approve("test", manifest, plan, Page(manifest));
        var changed = new SqlPlan(plan.CommandText, plan.Columns, plan.EffectiveParameters,
            plan.Pagination! with { CursorValues = [plan.Pagination!.CursorValues[0]] });

        Assert.Throws<AccessRejectedException>(() =>
            gate.EnsureApproved(approval, manifest, changed, Page(manifest)));
    }

    [Fact]
    public void A_relationship_to_the_same_entity_joins_the_child_alias()
    {
        var child = new ExecutionIRNode(2, ExecutionOperation.Traverse, new EntityId(3), [new FieldId(31)],
            new RelationshipId(8), null, []);
        var options = new SemanticQueryOptions(new SemanticRelationshipFilter(new RelationshipId(8),
            SemanticRelationshipQuantifier.Some,
            new SemanticFieldFilter(new FieldId(31), SemanticFilterOperator.Eq, 2)))
        {
            RelatedAuthorization = [new RelatedRowAuthorization(new RelationshipId(8), null)]
        };
        var root = new ExecutionIRNode(1, ExecutionOperation.Scan, new EntityId(3), [new FieldId(31)], null, null,
            [child], options);

        var sql = new SqlCompiler(Model).Compile(new ExecutionIR(root, [], Authority)).CommandText;

        Assert.Contains("ON \"t1\".\"id\" = \"t2\".\"manager_id\"", sql);
        Assert.Contains("WHERE \"t1\".\"id\" = \"s0\".\"manager_id\"", sql);
    }

    [Fact]
    public void A_subquery_that_drops_its_row_rule_is_refused()
    {
        var (ir, plan) = Compile("some");
        var rule = Regex.Match(plan.CommandText,
            "(\"s0\"\\.\"customer_id\") AND \\(+\"s0\"\\.\"tenant_id\" = @(\\w+)\\)+");
        Assert.True(rule.Success);
        var forged = new SqlPlan(plan.CommandText.Replace(rule.Value, rule.Groups[1].Value), plan.Columns,
            plan.EffectiveParameters.Where(x => x.Name != rule.Groups[2].Value).ToArray());

        Assert.Equal("access.predicate.mismatch",
            Verdict(Gate(SqlAccessDialect.Postgres, false), ExecutionManifest.From(ir), forged));
    }

    [Fact]
    public void A_context_value_read_only_inside_a_subquery_is_captured()
    {
        var (ir, plan) = Compile("some");
        var manifest = ExecutionManifest.From(ir);
        var gate = Gate(SqlAccessDialect.Postgres, false);
        var approval = gate.Approve("test", manifest, plan, Page(manifest));

        var other = new Foundgine.Core.Execution.ExecutionContext(
            new Dictionary<string, object?> { ["context.TenantId"] = 8 });

        Assert.Throws<AccessRejectedException>(() => gate.EnsureApproved(approval, manifest, plan, other));
    }

    [Fact]
    public void A_nested_subquery_must_stay_tied_to_the_one_around_it()
    {
        var reports = new RelationshipId(8);
        var filter = new SemanticRelationshipFilter(reports, SemanticRelationshipQuantifier.Some,
            new SemanticRelationshipFilter(reports, SemanticRelationshipQuantifier.None,
                new SemanticFieldFilter(new FieldId(31), SemanticFilterOperator.Eq, 2)));
        var options = new SemanticQueryOptions(filter)
        {
            RelatedAuthorization = [new RelatedRowAuthorization(reports, null)]
        };
        var ir = new ExecutionIR(new ExecutionIRNode(1, ExecutionOperation.Scan, new EntityId(3), [new FieldId(31)],
            null, null, [], options), [], Authority);
        var plan = new SqlCompiler(Model).Compile(ir);
        var manifest = ExecutionManifest.From(ir);
        var employee = Model.GetEntity(new EntityId(3));
        var gate = new AccessGate(
        [
            new ProviderRegistration("test", new SqlAccessInspector(Model, SqlAccessDialect.Postgres),
                Enum.GetValues<AccessGuarantee>().ToDictionary(x => x, _ => CapabilityLevel.Verified),
                new StorageBinding(
                    [new StorageEntity(employee.EntityId, "employee", [new StorageColumn(new FieldId(31), "Id", "id")])],
                    [new StorageRelationship(reports, "id", "manager_id", false, employee.EntityId)]))
        ]);

        Assert.Equal("approved", Verdict(gate, manifest, plan));

        // The inner rows now hang off the root instead of the rows around them.
        const string tied = "\"s0\".\"id\" = \"s1\".\"manager_id\"";
        Assert.Contains(tied, plan.CommandText);
        var forged = new SqlPlan(plan.CommandText.Replace(tied, "\"t1\".\"id\" = \"s1\".\"manager_id\""),
            plan.Columns, plan.EffectiveParameters);
        Assert.Equal("access.unprovable", Verdict(gate, manifest, forged));
    }

    [Theory]
    [InlineData("has-orders", "(EXISTS (SELECT 1 ")]
    [InlineData("no-orders", "(NOT EXISTS (SELECT 1 ")]
    public void A_count_written_as_existence_is_what_was_tested(string shape, string written) =>
        Assert.Contains(written, Compile(shape).Item2.CommandText);

    private static string Verdict(AccessGate gate, ExecutionManifest manifest, SqlPlan plan)
    {
        try
        {
            gate.Approve("test", manifest, plan, Page(manifest));
            return "approved";
        }
        catch (AccessRejectedException e)
        {
            return e.Code;
        }
    }

    private static (ExecutionIR, SqlPlan) Compile(string shape)
    {
        var ir = Read(shape);
        var options = new SqlCompilerOptions { OptionalChildRelationships = shape == "optional" };
        return (ir, new SqlCompiler(Model, options).Compile(ir));
    }

    private static AccessGate Gate(SqlAccessDialect dialect, bool optional, bool cursor = true) => new(
    [
        new ProviderRegistration("test", new SqlAccessInspector(Model, dialect),
            Enum.GetValues<AccessGuarantee>().ToDictionary(x => x, _ => CapabilityLevel.Verified),
            new StorageBinding(
                new ulong[] { 1, 2 }.Select(id => Model.GetEntity(new EntityId(id))).Select(e => new StorageEntity(
                    e.EntityId, e.EffectiveStorageName,
                    e.EffectiveFields.Select(f => new StorageColumn(f.Id, f.Name,
                        e.Columns.First(c => c.Id == f.Column!.ColumnId).EffectiveStorageName)).ToArray(), "id",
                    cursor)).ToArray(),
                [new StorageRelationship(new RelationshipId(7), "id", "customer_id", optional, new EntityId(2))]))
    ]);

    private static AuthorizationPredicate Column(string member) =>
        AuthorizationPredicate.Member(AuthorizationPredicate.ResourceParameter("row"), member);

    private static readonly AuthorizationPredicate Tenant = AuthorizationPredicate.Equal(Column("TenantId"),
        AuthorizationPredicate.Member(AuthorizationPredicate.ContextParameter("context"), "TenantId"));

    private static readonly SemanticPlanAuthorizationBinding Authority = new("test-contract", "test-authorization");

    private static ExecutionIR Read(string shape = "plain")
    {
        static SemanticFieldFilter F(ulong field, SemanticFilterOperator op, object? value) =>
            new(new FieldId(field), op, value);

        var open = F(13, SemanticFilterOperator.Eq, "open");
        SemanticFilterExpression filter = shape switch
        {
            "in" => F(13, SemanticFilterOperator.In, new[] { "open", "held" }),
            "null" => F(13, SemanticFilterOperator.Eq, null),
            "not-null" => F(13, SemanticFilterOperator.Neq, null),
            "or" => new SemanticOrFilter([open, F(14, SemanticFilterOperator.Gt, 5)]),
            "comparisons" => new SemanticAndFilter([
                F(14, SemanticFilterOperator.Gte, 1), F(14, SemanticFilterOperator.Lt, 9),
                F(14, SemanticFilterOperator.Lte, 8), F(13, SemanticFilterOperator.Neq, "closed")
            ]),
            "some" => Has(SemanticRelationshipQuantifier.Some),
            "none" => Has(SemanticRelationshipQuantifier.None),
            "all" => Has(SemanticRelationshipQuantifier.All),
            "count" => Aggregate(SemanticFilterAggregate.Count, null, SemanticAggregateFilterOperator.Gt, 3),
            "count-where" => Aggregate(SemanticFilterAggregate.Count, null, SemanticAggregateFilterOperator.Lte, 3,
                F(21, SemanticFilterOperator.Gt, 100)),
            "min" => Aggregate(SemanticFilterAggregate.Min, 21, SemanticAggregateFilterOperator.Gte, 4),
            "max" => Aggregate(SemanticFilterAggregate.Max, 21, SemanticAggregateFilterOperator.Lt, 4),
            "any-of" => new SemanticOrFilter([open, Has(SemanticRelationshipQuantifier.Some)]),
            "has-orders" => Aggregate(SemanticFilterAggregate.Count, null, SemanticAggregateFilterOperator.Gt, 0),
            "no-orders" => Aggregate(SemanticFilterAggregate.Count, null, SemanticAggregateFilterOperator.Eq, 0),
            _ => open
        };
        var rule = shape switch
        {
            "rule-or" => AuthorizationPredicate.Or(Tenant,
                AuthorizationPredicate.Equal(Column("Status"), AuthorizationPredicate.Constant("public"))),
            "rule-not" => AuthorizationPredicate.And(Tenant, AuthorizationPredicate.Not(
                AuthorizationPredicate.Equal(Column("Amount"), AuthorizationPredicate.Constant("5")))),
            _ => Tenant
        };
        var paged = shape is "page" or "hidden-cursor" or "sorted" || shape.StartsWith("top-");
        SemanticOrderTerm[]? order = shape switch
        {
            "order-count" or "top-count" or "top-hidden-key" =>
                [Over(SemanticOrderAggregate.Count, SemanticSortDirection.Desc)],
            "order-max" or "top-max" => [Over(SemanticOrderAggregate.Max, SemanticSortDirection.Asc)],
            _ => paged ? [new SemanticOrderTerm(new FieldId(13), SemanticSortDirection.Desc)] : null
        };
        var options = new SemanticQueryOptions(filter, order,
            paged || shape == "offset" ? 10 : null,
            shape is "offset" or "sorted" or "offset-only" ? 5 : null)
        {
            RelatedAuthorization = [new RelatedRowAuthorization(new RelationshipId(7), Tenant)]
        };
        var child = new ExecutionIRNode(2, ExecutionOperation.Traverse, new EntityId(2), [new FieldId(21)],
            new RelationshipId(7), null, [], null, Tenant);
        // "page" requests the order field; "hidden-cursor" orders by it without requesting it.
        // "top-hidden-key" requests neither sort value, so the key is hidden too.
        FieldId[] fields = shape switch
        {
            "page" => [new FieldId(11), new FieldId(13)],
            "top-hidden-key" => [new FieldId(13)],
            _ => [new FieldId(11)]
        };
        var root = new ExecutionIRNode(1, ExecutionOperation.Scan, new EntityId(1), fields, null, null,
            shape == "single-table" ? [] : [child], options, rule,
            shape switch
            {
                "has-orders" => AggregateExecutionStrategy.CountExistsShortCircuit,
                "no-orders" => AggregateExecutionStrategy.CountEmptyShortCircuit,
                _ => AggregateExecutionStrategy.Default
            });
        return new ExecutionIR(root, [], Authority);

        static SemanticFilterExpression Has(SemanticRelationshipQuantifier quantifier) =>
            new SemanticRelationshipFilter(new RelationshipId(7), quantifier,
                F(21, SemanticFilterOperator.Gt, 100));

        static SemanticFilterExpression Aggregate(SemanticFilterAggregate aggregate, ulong? field,
            SemanticAggregateFilterOperator op, object value, SemanticFilterExpression? predicate = null) =>
            new SemanticAggregateFilter(new RelationshipId(7), aggregate,
                field is { } id ? new FieldId(id) : null, op, value, predicate);

        static SemanticOrderTerm Over(SemanticOrderAggregate aggregate, SemanticSortDirection direction) =>
            new(new FieldId(21), direction, [new RelationshipId(7)], aggregate);
    }

    private sealed class Metadata : IMetadataProvider
    {
        private static EntityMetadata Entity(ulong id, string name, string storage,
            params (ulong Id, string Name, Type Type, string Column)[] fields)
        {
            var entity = new EntityId(id);
            ColumnReference Key(ulong field) => new(entity, new ColumnId(field + 100));
            return new EntityMetadata(entity, name,
                fields.Select(f => new ColumnMetadata(new ColumnId(f.Id + 100), f.Name, f.Column)).ToArray(), storage,
                fields.Select(f => new FieldMetadata(new FieldId(f.Id), f.Name, f.Type, Key(f.Id))).ToArray(),
                Key(fields[0].Id));
        }

        private readonly Dictionary<ulong, EntityMetadata> _entities = new()
        {
            [1] = Entity(1, "Customer", "sales.customer", (11, "Id", typeof(int), "id"),
                (12, "TenantId", typeof(int), "tenant_id"), (13, "Status", typeof(string), "status"),
                (14, "Amount", typeof(int), "amount")),
            [2] = Entity(2, "Order", "order", (21, "Id", typeof(int), "id"),
                (22, "TenantId", typeof(int), "tenant_id"), (23, "CustomerId", typeof(int), "customer_id")),
            [3] = Entity(3, "Employee", "employee", (31, "Id", typeof(int), "id"),
                (32, "ManagerId", typeof(int), "manager_id"))
        };

        public EntityMetadata GetEntity(EntityId id) => _entities[id.Value];

        public RelationshipMetadata GetRelationship(RelationshipId id) => id.Value == 8
            ? new(id, new EntityId(3), new EntityId(3), "Reports",
                new ColumnReference(new EntityId(3), new ColumnId(131)),
                new ColumnReference(new EntityId(3), new ColumnId(132)))
            : new(id, new EntityId(1), new EntityId(2), "Orders",
                new ColumnReference(new EntityId(1), new ColumnId(111)),
                new ColumnReference(new EntityId(2), new ColumnId(123)));

        public ModelMetadata GetModel(ModelId id) => throw new NotSupportedException();
        public ConnectionMetadata GetConnection(ConnectionId id) => throw new NotSupportedException();
        public ConversionMetadata? FindConversion(Type source, Type target) => null;
        public AuthorizationMetadata GetAuthorization(AuthorizationId id) => throw new NotSupportedException();
    }

    private static JsonElement Load()
    {
        using var stream = typeof(SqlAccessInspectorTests).Assembly.GetManifestResourceStream(
            "Foundgine.Security.Tests.sql-access-inspector-vectors.json")!;
        using var document = JsonDocument.Parse(stream);
        return document.RootElement.Clone();
    }
}
