using System.Globalization;
using System.Text.Json;

/// <summary>
/// A fixed pool of distinct, valid GraphQL queries sampled with a seeded, optionally Zipf-skewed distribution.
/// </summary>
/// <remarks>
/// The provider-plan cache key is the plan shape with pagination parameterized but filter VALUES included, so
/// each (customer, selection-set) pair is a distinct cache entry. Pool size relative to the cache capacity (256)
/// and the skew exponent therefore decide the hit rate. Every entry targets a customer that exists in the
/// fixture, so all entries cost about the same in the database and differ only in their plan key.
/// The pool contents and each worker's pick sequence are fully determined by the seeds, so a cold run and a
/// warm run receive the same request stream.
/// </remarks>
sealed class QueryPool
{
    // Selection-set variants. Different shapes are different cache keys even for the same customer.
    private static readonly string[] Selections =
    [
        "id customerKey firstName",
        "id customerKey firstName lastName fullName",
        "id customerKey fullName customerBankingRelationship { id customerBankingRelationshipKey }",
        "id customerKey customerBankingRelationship { id contract { id contractKey amount } }",
        """
        id customerKey firstName lastName fullName
        customerBankingRelationship { id customerBankingRelationshipKey
          contract { id contractKey amount transaction { id transactionKey amount balance } } }
        """
    ];

    private readonly string[] _bodies;
    private readonly string[] _fields;
    private readonly double[] _cdf;
    private readonly System.Collections.Concurrent.ConcurrentDictionary<int, Lazy<string[]>> _batches = new();

    /// <summary>Distinct batched documents generated per batch size above 1.</summary>
    public int BatchDocuments { get; init; } = 50;

    public int Size => _bodies.Length;
    public int Seed { get; }
    public double ZipfS { get; }
    public int DistinctAvailable { get; }

    public QueryPool(int size, double zipfS, int seed, int customerCount, Func<int, string> customerFirstName)
    {
        if (size <= 0) throw new ArgumentOutOfRangeException(nameof(size));
        if (zipfS < 0) throw new ArgumentOutOfRangeException(nameof(zipfS));
        if (customerCount <= 0) throw new ArgumentOutOfRangeException(nameof(customerCount));

        Seed = seed;
        ZipfS = zipfS;
        DistinctAvailable = customerCount * Selections.Length;

        // All (customer, selection) combinations, shuffled with a seeded RNG so the hot (low-rank) entries are
        // spread across customers and shapes instead of clustering on one selection set.
        var combos = new (int Customer, int Selection)[DistinctAvailable];
        var n = 0;
        for (var c = 1; c <= customerCount; c++)
            for (var v = 0; v < Selections.Length; v++)
                combos[n++] = (c, v);

        var shuffle = new Random(seed);
        for (var i = combos.Length - 1; i > 0; i--)
        {
            var j = shuffle.Next(i + 1);
            (combos[i], combos[j]) = (combos[j], combos[i]);
        }

        var take = Math.Min(size, combos.Length);
        _bodies = new string[take];
        _fields = new string[take];
        for (var i = 0; i < take; i++)
        {
            var (customer, selection) = combos[i];
            _fields[i] =
                $"customer(first: 1, where: {{ firstName: {{ eq: \"{customerFirstName(customer)}\" }} }}) " +
                $"{{ {Selections[selection]} }}";
            var query = $"query Q {{ {_fields[i]} }}";
            // Serialized once so JSON cost is not charged per request to either arm.
            _bodies[i] = JsonSerializer.Serialize(new { query });
        }

        // Zipf weights 1/rank^s (s = 0 is uniform).
        var weights = new double[take];
        var sum = 0.0;
        for (var i = 0; i < take; i++)
        {
            weights[i] = 1.0 / Math.Pow(i + 1, zipfS);
            sum += weights[i];
        }

        _cdf = new double[take];
        var acc = 0.0;
        for (var i = 0; i < take; i++)
        {
            acc += weights[i] / sum;
            _cdf[i] = acc;
        }

        _cdf[take - 1] = 1.0;
    }

    public string PickBody(Random rng) => _bodies[PickIndex(rng)];

    /// <summary>
    /// A request body asking for <paramref name="batchSize"/> pool queries as aliased root fields (q1..qN). Batch 1 is
    /// the single-query body. For larger batches a fixed, seeded set of <see cref="BatchDocuments"/> documents is
    /// generated once (each field drawn with the pool's skew) and requests pick among them, so that, like a real client,
    /// the same document is sent repeatedly.
    /// </summary>
    public string PickBody(Random rng, int batchSize)
    {
        if (batchSize == 1) return PickBody(rng);
        var documents = _batches.GetOrAdd(batchSize, size => new Lazy<string[]>(() => BuildBatches(size))).Value;
        return documents[rng.Next(documents.Length)];
    }

    private int PickIndex(Random rng)
    {
        var index = Array.BinarySearch(_cdf, rng.NextDouble());
        return index < 0 ? ~index : index;
    }

    private string[] BuildBatches(int batchSize)
    {
        var rng = new Random(unchecked(Seed * 31 + batchSize));
        var documents = new string[Math.Max(1, BatchDocuments)];
        for (var d = 0; d < documents.Length; d++)
        {
            var query = new System.Text.StringBuilder("query Batch {");
            for (var i = 1; i <= batchSize; i++)
                query.Append(" q").Append(i).Append(": ").Append(_fields[PickIndex(rng)]);
            documents[d] = JsonSerializer.Serialize(new { query = query.Append(" }").ToString() });
        }

        return documents;
    }

    public string Describe() =>
        string.Create(CultureInfo.InvariantCulture,
            $"size={Size} (max distinct={DistinctAvailable}), zipf s={ZipfS}, seed={Seed}");
}
