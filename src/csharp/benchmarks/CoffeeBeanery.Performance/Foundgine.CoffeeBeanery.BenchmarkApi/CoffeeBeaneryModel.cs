using Foundgine.Core.Semantic.Configuration;

namespace Foundgine.CoffeeBeanery.BenchmarkApi;

// Model classes: each is also its own storage type (see FoundgineIdentityEntityMap below). Member names equal the
// column names created by CoffeeBeanery.Database, so nothing needs a column mapping.
public sealed class Customer
{
    public int Id { get; init; }
    public Guid CustomerKey { get; init; }
    public string FirstName { get; init; } = "";
    public string LastName { get; init; } = "";
    public string FullName { get; init; } = "";
    public List<CustomerBankingRelationship> CustomerBankingRelationship { get; init; } = [];
}

public sealed class CustomerBankingRelationship
{
    public int Id { get; init; }
    public Guid CustomerBankingRelationshipKey { get; init; }
    public int CustomerId { get; init; }
    public List<Contract> Contract { get; init; } = [];
}

public sealed class Contract
{
    public int Id { get; init; }
    public Guid ContractKey { get; init; }
    public int ContractType { get; init; }
    public decimal Amount { get; init; }
    public int CustomerBankingRelationshipId { get; init; }
    public List<Transaction> Transaction { get; init; } = [];
}

public sealed class Transaction
{
    public int Id { get; init; }
    public Guid TransactionKey { get; init; }
    public decimal Amount { get; init; }
    public decimal Balance { get; init; }
    public int ContractId { get; init; }
}

/// <summary>
/// The whole Foundgine declaration for CoffeeBeanery, replacing the hand-built MetadataRegistry (numeric column ids,
/// manual relationship keys). Three statements, everything else by convention: the keys are the mapped Id members and
/// the foreign keys are found by name (Customer to CustomerId, Contract to CustomerBankingRelationshipId, and so on).
/// </summary>
public sealed class CoffeeBeaneryModel : FoundgineModel
{
    public override void Configure(FoundgineModelBuilder model)
    {
        // Relationships (collections; the foreign key sits on the target and is found by name).
        model.Semantic<Customer>(s => s.HasRelationship(x => x.CustomerBankingRelationship).To<CustomerBankingRelationship>());
        model.Semantic<CustomerBankingRelationship>(s => s.HasRelationship(x => x.Contract).To<Contract>());
        model.Semantic<Contract>(s => s.HasRelationship(x => x.Transaction).To<Transaction>());

        // Physical tables: the EF migration puts them in the Banking and Lending schemas.
        model.Persistence<Customer>(p => p.ToTable("Customer", "Banking"));
        model.Persistence<CustomerBankingRelationship>(p => p.ToTable("CustomerBankingRelationship", "Banking"));
        model.Persistence<Contract>(p => p.ToTable("Contract", "Lending"));
        model.Persistence<Transaction>(p => p.ToTable("Transaction", "Lending"));

        // Model == storage type.
        model.Configure<FoundgineIdentityEntityMap<Customer>>();
        model.Configure<FoundgineIdentityEntityMap<CustomerBankingRelationship>>();
        model.Configure<FoundgineIdentityEntityMap<Contract>>();
        model.Configure<FoundgineIdentityEntityMap<Transaction>>();
    }
}
