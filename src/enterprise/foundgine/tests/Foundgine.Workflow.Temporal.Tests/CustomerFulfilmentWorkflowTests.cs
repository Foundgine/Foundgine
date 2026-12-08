using System.Text.Json;
using Foundgine.Workflow.Temporal;
using Temporalio.Activities;
using Temporalio.Client;
using Temporalio.Exceptions;
using Temporalio.Testing;
using Temporalio.Worker;
using Xunit;

namespace Foundgine.Workflow.Temporal.Tests;

/// <summary>The same four cases as the Java adapter's CustomerFulfilmentWorkflowTest.</summary>
public sealed class CustomerFulfilmentWorkflowTests
{
    private const string OrchestrationQueue = "orchestration";

    private static Dictionary<string, object?> Row(params (string, object?)[] kv) => kv.ToDictionary(x => x.Item1, x => x.Item2);

    /// <summary>Stands in for a domain: records what it was asked and answers by the entity named in the intent.</summary>
    public sealed class FakeDomain(Dictionary<string, List<Dictionary<string, object?>>> byEntity, string? failWith = null, bool omitRows = false)
    {
        public List<FragmentRequest> Seen { get; } = [];

        [Activity(CustomerFulfilmentWorkflow.ReadActivity)]
        public Task<FragmentResult> Read(FragmentRequest request)
        {
            lock (Seen) Seen.Add(request);
            if (failWith is not null) throw new ApplicationFailureException("not allowed", failWith, nonRetryable: true);
            if (omitRows) return Task.FromResult(new FragmentResult(new FragmentData(0, null!))); // outside the contract: no rows list
            var rows = byEntity.GetValueOrDefault(request.Intent["read"].ToString()!) ?? [];
            return Task.FromResult(new FragmentResult(new FragmentData(rows.Count, rows)));
        }
    }

    /// <summary>Runs the workflow worker and both fake domains against a time-skipping server; returns the result as JSON.</summary>
    private static async Task<JsonElement> RunAsync(FakeDomain crm, FakeDomain erp, string workflowId, int customerId = 7)
    {
        await using var env = await WorkflowEnvironment.StartTimeSkippingAsync();
        using var workflows = new TemporalWorker(env.Client,
            new TemporalWorkerOptions(OrchestrationQueue).AddWorkflow<CustomerFulfilmentWorkflow>());
        using var crmWorker = new TemporalWorker(env.Client, new TemporalWorkerOptions("crm").AddAllActivities(crm));
        using var erpWorker = new TemporalWorker(env.Client, new TemporalWorkerOptions("erp").AddAllActivities(erp));
        return await workflows.ExecuteAsync(() => crmWorker.ExecuteAsync(() => erpWorker.ExecuteAsync(async () =>
        {
            var handle = await env.Client.StartWorkflowAsync("CustomerFulfilmentWorkflow",
                [new CustomerFulfilmentInput("t1", "corr-1", customerId)],
                new WorkflowOptions(workflowId, OrchestrationQueue));
            return await handle.GetResultAsync<JsonElement>();
        }))).WaitAsync(TimeSpan.FromSeconds(60)); // a workflow that would hang must fail the test, not stall the run
    }

    private static ApplicationFailureException? ApplicationFailure(Exception e)
    {
        for (Exception? x = e; x is not null; x = x.InnerException)
            if (x is ApplicationFailureException af) return af;
        return null;
    }

    [Fact]
    public async Task Stitches_customer_through_orders_to_shipments_and_invoices()
    {
        var crm = new FakeDomain(new() { ["Customer"] = [Row(("Name", "Acme"), ("Id", 7))] });
        var erp = new FakeDomain(new()
        {
            // 7.0m on purpose: it serializes as 7.0, and must still join to the CRM's 7.
            ["Customer"] = [Row(("Name", "Acme ERP"), ("CrmCustomerId", 7.0m), ("ErpCustomerId", "C-1"))],
            ["SalesOrder"] = [Row(("Status", "Open"), ("Total", 10), ("ErpCustomerId", "C-1"), ("ErpOrderId", "SO-1"))],
            ["Shipment"] = [Row(("Status", "Sent"), ("Carrier", "X"), ("TrackingNumber", "T1"), ("ErpOrderId", "SO-1"))],
            ["Invoice"] = [Row(("InvoiceNumber", "I-1"), ("Total", 10), ("Status", "Paid"), ("ErpOrderId", "SO-1"))]
        });

        var result = await RunAsync(crm, erp, "fulfil-ok");

        Assert.Equal(1, result.GetProperty("rows").GetArrayLength());
        var customer = result.GetProperty("rows")[0];
        Assert.Equal("Acme", customer.GetProperty("Name").GetString());
        var order = customer.GetProperty("erpCustomer")[0].GetProperty("orders")[0];
        Assert.Equal(1, order.GetProperty("shipments").GetArrayLength());
        Assert.Equal(1, order.GetProperty("invoices").GetArrayLength());
        Assert.Equal(0, result.GetProperty("truncated").GetArrayLength());
        Assert.Equal("t1", Assert.Single(crm.Seen).TenantId);
        Assert.Equal(4, erp.Seen.Count); // customer, orders, shipments, invoices
    }

    [Fact]
    public async Task A_customer_with_no_erp_customer_reads_nothing_further()
    {
        var crm = new FakeDomain(new() { ["Customer"] = [Row(("Name", "Acme"), ("Id", 7))] });
        var erp = new FakeDomain([]);

        var result = await RunAsync(crm, erp, "fulfil-empty");

        Assert.Equal(1, result.GetProperty("rows").GetArrayLength());
        Assert.Equal(0, result.GetProperty("rows")[0].GetProperty("erpCustomer").GetArrayLength());
        Assert.Single(erp.Seen); // only the ERP customer read; nothing to join, so no order, shipment or invoice reads
    }

    [Fact]
    public async Task A_denied_read_fails_the_workflow_and_is_not_retried()
    {
        var crm = new FakeDomain([], failWith: "Unauthorized");

        var e = await Assert.ThrowsAsync<WorkflowFailedException>(() => RunAsync(crm, new FakeDomain([]), "fulfil-denied"));

        Assert.Equal("Unauthorized", ApplicationFailure(e)?.ErrorType);
        Assert.Single(crm.Seen);
    }

    [Fact]
    public async Task A_malformed_answer_ends_the_workflow_with_StitchRejected_and_is_not_retried()
    {
        var crm = new FakeDomain([], omitRows: true);

        var e = await Assert.ThrowsAsync<WorkflowFailedException>(() => RunAsync(crm, new FakeDomain([]), "fulfil-malformed"));

        Assert.Equal("StitchRejected", ApplicationFailure(e)?.ErrorType);
        Assert.Single(crm.Seen); // ending the workflow, not failing the workflow task, so no replay storm
    }
}
