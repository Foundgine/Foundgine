using System;
using System.Collections.Generic;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Metadata.Builders;

namespace CoffeeBeanery.Database;

public partial class Transaction : Process
{
    public Transaction()
    {
        Schema = CoffeeBeanery.Database.Schema.Lending;
    }
}

public class TransactionEntityConfiguration : IEntityTypeConfiguration<Transaction>
{
    private readonly string _schema;

    public TransactionEntityConfiguration(string schema)
    {
        _schema = schema;
    }

    public void Configure(EntityTypeBuilder<Transaction> builder)
    {
        builder.ToTable(nameof(Transaction), _schema);

        builder.HasKey(c => c.Id);

        builder.HasIndex(c => c.TransactionKey).IsUnique();
        builder.HasIndex(c => new { c.ContractId, c.Id });

        builder.Property(c => c.ProcessedDateTime).HasDefaultValueSql("(now() at time zone 'utc')");
    }
}
