package io.mcpguard.settlement.mcp;

import io.mcpguard.settlement.domain.DeterministicReconciler;
import io.mcpguard.settlement.guardrail.ApprovalGateService;
import io.mcpguard.settlement.telemetry.ToolExecutionAuditLog;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Service;
import org.springframework.validation.annotation.Validated;

/**
 * Read-only deterministic MCP tools exposing exact BigDecimal batch reconciliation and
 * customer-scoped refundable order lookup without allowing LLMs to perform mental arithmetic
 * or guess order identifiers from untrusted chat text.
 */
@Service
@Validated
public class ReconciliationMcpTools {

    private final DeterministicReconciler reconciler;
    private final ApprovalGateService approvalGateService;
    private final ToolExecutionAuditLog auditLog;

    public ReconciliationMcpTools(
            DeterministicReconciler reconciler,
            ApprovalGateService approvalGateService,
            ToolExecutionAuditLog auditLog) {
        this.reconciler = reconciler;
        this.approvalGateService = approvalGateService;
        this.auditLog = auditLog;
    }

    @Tool(
            name = "reconcile_settlement_batch",
            description = "Deterministically reconcile settlement batch invoices against captured gateway amounts using exact Java BigDecimal arithmetic. Read-only."
    )
    public DeterministicReconciler.BatchReconciliationReport reconcileSettlementBatch(
            @ToolParam(description = "Settlement batch identifier (letters, digits, '-' or '_'), e.g. BATCH-2026-11")
            @NotBlank
            @Size(max = 64)
            @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9_-]*$", message = "must contain only letters, digits, '-' or '_'")
            String batchId) {
        long startNanos = System.nanoTime();
        DeterministicReconciler.BatchReconciliationReport report = reconciler.reconcileBatch(batchId);
        long durationMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

        auditLog.recordBatchReconciliation(batchId, report.totalRefundableOvercharge(), durationMs);
        return report;
    }

    @Tool(
            name = "list_customer_refundable_orders",
            description = "List all orders belonging to a verified customer email along with exact Java-computed remaining overcharge and maximum refundable balance. Read-only; call this before submitting a customer refund."
    )
    public ApprovalGateService.CustomerRefundableOrdersReport listCustomerRefundableOrders(
            @ToolParam(description = "Verified customer email address, e.g. billing@northwind.dev")
            @NotBlank
            @Size(max = 128)
            @Email
            String customerEmail) {
        long startNanos = System.nanoTime();
        ApprovalGateService.CustomerRefundableOrdersReport report =
                approvalGateService.listCustomerRefundableOrders(customerEmail);
        long durationMs = Duration.ofNanos(System.nanoTime() - startNanos).toMillis();

        auditLog.record(
                "list_customer_refundable_orders",
                null,
                null,
                null,
                "CUSTOMER_ORDERS_READ_ONLY",
                "READ_ONLY_CUSTOMER_ORDER_LOOKUP",
                null,
                durationMs);
        return report;
    }
}
