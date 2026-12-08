using Foundgine.Stitching;
using OrderToCash;

// Verifier and Native AOT smoke application of the stitching library.
//   OrderToCash                      run the checks
//   OrderToCash print                write the composition contract to stdout
//   OrderToCash write <file>         write the composition contract to <file> (UTF-8, LF)
// It prints STITCHING-OK only after every check passed, so a native run is proven by the marker and the exit code.

var failures = new List<string>();

void Check(string what, bool ok)
{
    if (!ok) failures.Add(what);
}

// 1. The order-to-cash declaration builds, and builds the same bytes every time.
var json = new OrderToCashModel().Build().ToJson();
Check("the declaration builds the same contract twice", json == new OrderToCashModel().Build().ToJson());

switch (args)
{
    case ["print"]:
        Console.Out.Write(json);
        return 0;
    case ["write", var target]:
        File.WriteAllText(target, json, new System.Text.UTF8Encoding(false));
        return 0;
}

// 2. The compiled model is what the declaration says.
var model = new OrderToCashModel().Build();
Check("two domains", model.Domains.Count == 2 && model.Domains[0].Name == "crm" && model.Domains[1].TaskQueue == "erp");
Check("four links", model.Links.Count == 4);
var first = model.Links[0];
Check("a link goes from the source key to the target foreign key",
    first is { Name: "crm-customer-to-erp-customer", From: { Domain: "crm", Entity: "Customer", Field: "Id" },
        To: { Domain: "erp", Entity: "Customer", Field: "CrmCustomerId" } });
var concept = model.Concepts.Single();
Check("one concept with five fragments", concept.Name == "customer-order-fulfilment" && concept.Fragments.Count == 5);
Check("the subject names its lookup key", concept.Subject is { Field.Field: "Name", SelectedBy: "Id" });
Check("a fragment keeps its filter and its take", concept.Fragments[2] is { Take: 50, Bind: FragmentBind.First }
    && concept.Fragments[2].Filters is [{ Key: "Status", Value: "Open" }]);
Check("take defaults to the reads' default", concept.Fragments[3].Take == StitchingLimits.DefaultTake);

// 3. HasForeignKeyOnSource: the key sits on the source, from/to still run source -> target.
var reversed = new Declared(m => m
    .Domain("crm", "crm", "crm.v1.json", d => d.Semantic<CrmCustomer>(s => s.ToEntity("Customer")))
    .Domain("erp", "erp", "erp.v1.json", d => d.Semantic<ErpCustomer>(s => s.ToEntity("Customer")))
    .Connection(c => c.HasRelationship<ErpCustomer, CrmCustomer>("erp-to-crm")
        .Using<ErpCustomer, CrmCustomer>()
        .HasForeignKeyOnSource(x => x.CrmCustomerId)
        .References(x => x.Id))
    .Concept("c", c => c.Subject<CrmCustomer>(x => x.Name).Anchor<CrmCustomer>()
        .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id, x => x.Name)))).Build();
Check("a source-side foreign key links source field to target key",
    reversed.Links[0] is { From: { Domain: "erp", Field: "CrmCustomerId" }, To: { Domain: "crm", Field: "Id" } });

// 4. Everything wrong is rejected, all at once, with the reason.
void Rejects(string what, string expected, Action<FoundgineModelRegistrar<StitchingConfiguration>> declare)
{
    try
    {
        new Declared(declare).Build();
        failures.Add($"{what}: was accepted");
    }
    catch (InvalidOperationException e) when (e.Message.Contains(expected, StringComparison.Ordinal))
    {
    }
    catch (Exception e)
    {
        failures.Add($"{what}: expected '{expected}', got {e.GetType().Name}: {e.Message}");
    }
}

void Scaffold(FoundgineModelRegistrar<StitchingConfiguration> m) => m
    .Domain("crm", "crm", "crm.v1.json", d => d.Semantic<CrmCustomer>(s => s.ToEntity("Customer")))
    .Domain("erp", "erp", "erp.v1.json", d => d
        .Semantic<ErpCustomer>(s => s.ToEntity("Customer"))
        .Semantic<ErpSalesOrder>(s => s.ToEntity("SalesOrder")))
    .Connection(c =>
    {
        c.HasRelationship<CrmCustomer, ErpCustomer>("l1").Using<CrmCustomer, ErpCustomer>()
            .HasForeignKey(x => x.CrmCustomerId).References(x => x.Id);
        c.HasRelationship<ErpCustomer, ErpSalesOrder>("l2").Using<ErpCustomer, ErpSalesOrder>()
            .HasForeignKey(x => x.ErpCustomerId).References(x => x.ErpCustomerId);
    });

void RejectsConcept(string what, string expected, Action<FoundgineConceptBuilder> concept) =>
    Rejects(what, expected, m =>
    {
        Scaffold(m);
        m.Concept("c", concept);
    });

FoundgineConceptBuilder Valid(FoundgineConceptBuilder c) => c
    .Subject<CrmCustomer>(x => x.Name, x => x.Id)
    .Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id, x => x.Name).Take(2))
    .Fragment("b", f => f.Reads<ErpCustomer>(x => x.ErpCustomerId).After("a").Link("l1").Bind(FragmentBind.Single).Take(1));

Check("the scaffold alone is valid",
    new Declared(m => { Scaffold(m); m.Concept("c", c => Valid(c)); }).Build().Concepts.Count == 1);

Rejects("no domain", "registers no domain", _ => { });
Rejects("domain name", "domain Crm:", m => m.Domain("Crm", "q", "v.json", _ => { }));
Rejects("same task queue", "task queue 'crm' is registered twice", m => m
    .Domain("crm", "crm", "v.json", _ => { }).Domain("erp", "crm", "v.json", _ => { }));
Rejects("same entity name", "entity 'Customer' is declared twice", m => m
    .Domain("crm", "crm", "v.json", d => d.Semantic<CrmCustomer>(s => s.ToEntity("Customer"))
        .Semantic<ErpCustomer>(s => s.ToEntity("Customer"))));
Rejects("link to an undeclared type", "Undeclared is not declared by any domain", m => m
    .Domain("crm", "crm", "v.json", d => d.Semantic<CrmCustomer>(s => s.ToEntity("Customer")))
    .Connection(c => c.HasRelationship<CrmCustomer, Undeclared>("l").Using<CrmCustomer, Undeclared>()
        .HasForeignKey(x => x.Id).References(x => x.Id)));
Rejects("key types differ", "have different types", m =>
{
    Scaffold(m);
    m.Connection(c => c.HasRelationship<CrmCustomer, ErpSalesOrder>("l3").Using<CrmCustomer, ErpSalesOrder>()
        .HasForeignKey(x => x.Status).References(x => x.Id));
});
Rejects("Using names other types", "Using<,>() must name the same contract types", m =>
{
    Scaffold(m);
    m.Connection(c => c.HasRelationship<CrmCustomer, ErpCustomer>("l3").Using<ErpCustomer, ErpCustomer>()
        .HasForeignKey(x => x.CrmCustomerId).References(x => x.CrmCustomerId));
});
Rejects("Using missing", "Using<,>() is missing", m =>
{
    Scaffold(m);
    m.Connection(c => c.HasRelationship<CrmCustomer, ErpCustomer>("l3"));
});
Rejects("link declared twice", "link l1: declared twice", m =>
{
    Scaffold(m);
    m.Connection(c => c.HasRelationship<CrmCustomer, ErpCustomer>("l1").Using<CrmCustomer, ErpCustomer>()
        .HasForeignKey(x => x.CrmCustomerId).References(x => x.Id));
});
RejectsConcept("no subject", "needs a subject", c => c.Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id)));
RejectsConcept("no anchor", "needs at least one anchor", c => c.Subject<CrmCustomer>(x => x.Name)
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id)));
RejectsConcept("no fragment", "needs 1 to 8 fragments", c => c.Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>());
RejectsConcept("too many fragments", "needs 1 to 8 fragments", c =>
{
    c.Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>();
    for (var i = 0; i < 9; i++) c.Fragment("f" + i, f => f.Reads<CrmCustomer>(x => x.Id));
});
RejectsConcept("duplicate fragment id", "fragment a: duplicate id", c => Valid(c)
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id)));
RejectsConcept("first fragment is not the subject", "the first fragment must read the concept subject", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<ErpCustomer>(x => x.ErpCustomerId)));
RejectsConcept("later fragment without a link", "needs a link", c => Valid(c)
    .Fragment("c", f => f.Reads<ErpSalesOrder>(x => x.ErpOrderId)));
RejectsConcept("unknown link", "unknown link nope", c => c.Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id))
    .Fragment("b", f => f.Reads<ErpCustomer>(x => x.ErpCustomerId).After("a").Link("nope").Bind(FragmentBind.Single)));
RejectsConcept("parent not yet declared", "after 'later' must precede it", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id))
    .Fragment("b", f => f.Reads<ErpCustomer>(x => x.ErpCustomerId).After("later").Link("l1").Bind(FragmentBind.Single)));
RejectsConcept("link ends elsewhere", "link l2 does not end at this entity", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id))
    .Fragment("b", f => f.Reads<ErpCustomer>(x => x.ErpCustomerId).After("a").Link("l2").Bind(FragmentBind.Single)));
RejectsConcept("link starts elsewhere", "link l2 does not start at parent a", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id))
    .Fragment("b", f => f.Reads<ErpSalesOrder>(x => x.ErpOrderId).After("a").Link("l2").Bind(FragmentBind.Single)));
RejectsConcept("parent does not select the link field", "parent a does not select Id", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Name))
    .Fragment("b", f => f.Reads<ErpCustomer>(x => x.ErpCustomerId).After("a").Link("l1").Bind(FragmentBind.Single)));
RejectsConcept("linked fragment without parent", "needs a parent in 'after'", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id))
    .Fragment("b", f => f.Reads<ErpCustomer>(x => x.ErpCustomerId).Link("l1").Bind(FragmentBind.Single)));
RejectsConcept("no bind", "bind must be single, first or map", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id))
    .Fragment("b", f => f.Reads<ErpCustomer>(x => x.ErpCustomerId).After("a").Link("l1")));
RejectsConcept("map over too many parent rows", "a list filter holds at most 50", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id))
    .Fragment("b", f => f.Reads<ErpCustomer>(x => x.ErpCustomerId).After("a").Link("l1").Bind(FragmentBind.Map)));
RejectsConcept("one fragment, two entities", "one fragment reads one entity", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>()
    .Fragment("a", f => f.Reads<CrmCustomer>(x => x.Id).Where<ErpCustomer>(x => x.Name, "x")));
RejectsConcept("fragment without fields", "reads no field", c => c
    .Subject<CrmCustomer>(x => x.Name).Anchor<ErpSalesOrder>().Fragment("a", _ => { }));

// 5. Registration mistakes fail where they are made.
try
{
    new Declared(m => m
        .Domain("crm", "crm", "v.json", d => d.Semantic<CrmCustomer>(_ => { }))
        .Domain("erp", "erp", "v.json", d => d.Semantic<CrmCustomer>(_ => { }))).Build();
    failures.Add("one contract type in two domains: was accepted");
}
catch (InvalidOperationException e) when (e.Message.Contains("configured more than once", StringComparison.Ordinal))
{
}

try
{
    new Declared(m => m.Domain("crm", "a", "v", _ => { }).Domain("crm", "b", "v", _ => { })).Build();
    failures.Add("a domain registered twice: was accepted");
}
catch (InvalidOperationException e) when (e.Message.Contains("registered more than once", StringComparison.Ordinal))
{
}

// 6. A selector that is not a plain member is refused, not guessed.
try
{
    new Declared(m => m
        .Domain("crm", "crm", "v.json", d => d.Semantic<CrmCustomer>(s => s.ToEntity("Customer")))
        .Concept("c", c => c.Subject<CrmCustomer>(x => x.Name.Length))).Build();
    failures.Add("a computed selector: was accepted");
}
catch (ArgumentException)
{
}

if (failures.Count > 0)
{
    foreach (var failure in failures) Console.Error.WriteLine("FAIL " + failure);
    return 1;
}

Console.WriteLine("STITCHING-OK");
return 0;

sealed class Declared(Action<FoundgineModelRegistrar<StitchingConfiguration>> configure) : FoundgineModel<StitchingConfiguration>
{
    public override void Configure(FoundgineModelRegistrar<StitchingConfiguration> model) => configure(model);
}

sealed class Undeclared
{
    public int Id { get; init; }
}
