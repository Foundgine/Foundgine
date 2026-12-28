using System.Globalization;
using System.Text;

namespace Foundgine.Benchmarks.Customer360.Costing;

/// <summary>
/// What a run would cost, and draw, on Google Cloud. Times, tokens and calls come from the run; prices and power are
/// published figures applied to them. Nothing here is read from a bill or a power meter.
/// </summary>
public static class CloudEstimate
{
    // Cloud Run, request-based billing, Tier 1 (us-central1) list prices, checked 2026-12-29. Free tier ignored.
    private const double VcpuSecondUsd = 0.000024, GibSecondUsd = 0.0000025, RequestUsd = 0.40 / 1_000_000;
    private const double Vcpu = 1, Gib = 0.5;
    // Cloud Carbon Footprint coefficients for GCP at 50% utilisation: 0.71 to 4.26 W per vCPU, 0.392 W per GB, PUE 1.1.
    private const double Watts = (Vcpu * (0.71 + 0.5 * (4.26 - 0.71)) + Gib * 0.392) * 1.1;
    // Median Gemini Apps text prompt (arXiv 2508.15734). A proxy: not a figure for the model under test.
    private const double WhPerModelCall = 0.24;

    /// <remarks>Inference is null when the provider did not report usage or no price is configured.</remarks>
    public sealed record Run(string Arm, double Milliseconds, int ModelCalls, double? Inference, bool Correct);

    public static string Table(IEnumerable<Run> runs)
    {
        static string N(double? v) => v?.ToString("G3", CultureInfo.InvariantCulture) ?? "not measured";
        var sb = new StringBuilder("### Cost and energy on Google Cloud (estimate)\n\n");
        sb.Append("| Approach | Inference $ | Cloud Run $ | Total $ | $ per 1,000 cases | $ per 1,000 correct | Compute Wh | Model Wh | Wh per 1,000 cases |\n");
        sb.Append("| --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        foreach (var arm in runs.GroupBy(r => r.Arm))
        {
            var n = arm.Count();
            var correct = arm.Count(r => r.Correct);
            double? inference = arm.Any(r => r.Inference is null) ? null : arm.Sum(r => r.Inference!.Value);
            // Billed time is rounded up to 100 ms per request; energy uses the time actually spent.
            var cloudRun = arm.Sum(r => Math.Max(1, Math.Ceiling(r.Milliseconds / 100)) * 0.1 * (Vcpu * VcpuSecondUsd + Gib * GibSecondUsd) + RequestUsd);
            var total = inference + cloudRun;
            var compute = arm.Sum(r => r.Milliseconds) / 1000 * Watts / 3600;
            var model = arm.Sum(r => r.ModelCalls) * WhPerModelCall;
            sb.Append($"| {arm.Key} | {N(inference)} | {N(cloudRun)} | {N(total)} | {N(total / n * 1000)} | {(correct == 0 ? "n/a" : N(total / correct * 1000))} | {N(compute)} | {N(model)} | {N((compute + model) / n * 1000)} |\n");
        }
        sb.Append("\nAssumes one Cloud Run request per case on 1 vCPU and 0.5 GiB. Time was measured on the machine that ran the test, not on Cloud Run.\n");
        sb.Append("Domain hosts, databases, network and idle instances are not included. Energy is estimated, not measured.\n");
        return sb.ToString();
    }
}
