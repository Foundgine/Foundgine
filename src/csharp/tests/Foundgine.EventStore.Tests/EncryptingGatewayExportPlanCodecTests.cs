using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic;
using Foundgine.Providers.Gateway.Approvals;
using Foundgine.Runtime;
using Xunit;

namespace Foundgine.EventStore.Tests;

/// <summary>DB-free tests; mirrors Java EncryptingFoundgineGatewayExportPlanCodecTest.</summary>
public sealed class EncryptingGatewayExportPlanCodecTests
{
    private readonly Keys _keys = new();
    private readonly Inner _inner = new();
    private readonly EncryptingFoundgineGatewayExportPlanCodec _codec;

    public EncryptingGatewayExportPlanCodecTests() => _codec = new(_inner, _keys);

    [Fact]
    public void Round_trip_hides_the_serialized_plan()
    {
        var plan = Plan();
        var first = _codec.EncodePlan(plan);

        Assert.DoesNotContain("secret-plan", first);
        Assert.Contains("\"kid\":\"k1\"", first);
        Assert.Same(plan, _codec.DecodePlan(first));
        Assert.NotEqual(first, _codec.EncodePlan(plan));
    }

    [Fact]
    public void Rotation_keeps_older_payloads_readable_until_their_key_is_retired()
    {
        var plan = Plan();
        var old = _codec.EncodePlan(plan);
        _keys.CurrentKeyId = "k2";

        Assert.Contains("\"kid\":\"k2\"", _codec.EncodePlan(plan));
        Assert.Same(plan, _codec.DecodePlan(old));

        _keys.Store.Remove("k1");
        Assert.Throws<InvalidOperationException>(() => _codec.DecodePlan(old));
    }

    [Fact]
    public void An_altered_payload_never_reaches_the_host_codec()
    {
        var envelope = _codec.EncodePlan(Plan());
        var at = envelope.IndexOf("\"c\":\"", StringComparison.Ordinal) + 5;
        var tampered = envelope[..at] + (envelope[at] == 'A' ? 'B' : 'A') + envelope[(at + 1)..];

        foreach (var bad in new[]
                 {
                     tampered, envelope.Replace("\"kid\":\"k1\"", "\"kid\":\"k2\""), "secret-plan-0"
                 })
            Assert.Throws<InvalidOperationException>(() => _codec.DecodePlan(bad));
        Assert.Equal(0, _inner.Decoded);
    }

    private static PlanApproval Plan() => new(new SemanticRequest(new EntityId(1), []), "id", "fingerprint",
        "model", 1, 1, 1, 1, "alice", DateTimeOffset.UtcNow);

    private sealed class Keys : IFoundgineGatewayApprovalKeyProvider
    {
        public readonly Dictionary<string, byte[]> Store = new()
        {
            ["k1"] = new byte[32], ["k2"] = Enumerable.Repeat((byte)7, 32).ToArray()
        };
        public string CurrentKeyId { get; set; } = "k1";
        public byte[] GetKey(string keyId) => Store.TryGetValue(keyId, out var key)
            ? key : throw new InvalidOperationException("unknown or retired key " + keyId);
    }

    private sealed class Inner : IFoundgineGatewayExportPlanCodec
    {
        private readonly List<PlanApproval> _plans = [];
        public int Decoded { get; private set; }

        public string EncodePlan(PlanApproval plan)
        {
            _plans.Add(plan);
            return "secret-plan-" + (_plans.Count - 1);
        }

        public PlanApproval DecodePlan(string payload)
        {
            Decoded++;
            return _plans[int.Parse(payload["secret-plan-".Length..])];
        }
    }
}
