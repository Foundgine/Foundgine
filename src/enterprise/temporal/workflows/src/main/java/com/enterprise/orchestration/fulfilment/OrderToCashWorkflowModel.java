package com.enterprise.orchestration.fulfilment;

import com.foundgine.workflow.Cardinality;
import com.foundgine.workflow.ExecutionGraph;
import com.foundgine.workflow.Metadata.WorkflowLink;
import com.foundgine.workflow.StitchingException;
import com.foundgine.workflow.VocabularyContract;
import com.foundgine.workflow.WorkflowModel;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Java counterpart of {@code OrderToCash.Workflow.OrderToCashWorkflowModel} (C#): CRM plus ERP joined by four links. Only the
 * links are written here; entities, fields, keys and the readable boundary come from each domain's published vocabulary.
 *
 * <p>One difference from C#: C# compiles the CRM side from {@code CrmModel}, here both domains are read from
 * {@code contracts/semantic/*.vocabulary.v1.json} (on the classpath under {@code semantic/}). The two must describe the same
 * CRM; the conformance script prints a hash of what each language read so a drift shows up.
 */
public final class OrderToCashWorkflowModel {
    private OrderToCashWorkflowModel() {}

    public static WorkflowModel create() {
        return create(read("semantic/crm.vocabulary.v1.json"), read("semantic/erp.vocabulary.v1.json"));
    }

    public static WorkflowModel create(String crmVocabularyJson, String erpVocabularyJson) {
        return WorkflowModel.compose(
            List.of(VocabularyContract.read(crmVocabularyJson, "crm"), VocabularyContract.read(erpVocabularyJson, "erp")),
            List.of(
                new WorkflowLink("erpCustomer", "crm", "Customer", "Id", "erp", "Customer", "CrmCustomerId", Cardinality.ONE),
                new WorkflowLink("orders", "erp", "Customer", "ErpCustomerId", "erp", "SalesOrder", "ErpCustomerId", Cardinality.MANY),
                new WorkflowLink("shipments", "erp", "SalesOrder", "ErpOrderId", "erp", "Shipment", "ErpOrderId", Cardinality.MANY),
                new WorkflowLink("invoices", "erp", "SalesOrder", "ErpOrderId", "erp", "Invoice", "ErpOrderId", Cardinality.MANY)));
    }

    /** The customer-order-fulfilment question as a plan: customer, its ERP customer, open orders with shipments and invoices. */
    public static ExecutionGraph customerFulfilment(WorkflowModel model, int customerId) {
        return model.from("crm", "Customer").select("Name").where("Id", customerId).take(2)
            .include("erpCustomer").select("Name")
            .thenInclude("orders").select("Status", "Total").where("Status", "Open").take(50)
            .thenInclude("shipments").select("Status", "Carrier", "TrackingNumber")
            .include("erpCustomer").thenInclude("orders").thenInclude("invoices").select("InvoiceNumber", "Total", "Status")
            .build();
    }

    private static String read(String resource) {
        try (InputStream in = OrderToCashWorkflowModel.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) throw new StitchingException("The vocabulary " + resource + " is not on the classpath.");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new StitchingException("Could not read " + resource + ": " + e.getMessage());
        }
    }
}
