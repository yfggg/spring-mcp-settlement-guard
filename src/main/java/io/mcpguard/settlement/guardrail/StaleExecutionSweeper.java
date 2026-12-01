package io.mcpguard.settlement.guardrail;

import io.mcpguard.settlement.config.GuardrailProperties;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Periodic background recovery and TTL sweep:
 * - freezes idempotency keys stuck in IN_PROGRESS and payout reservations stuck in EXECUTING;
 * - transitions overdue PENDING_APPROVAL holds to EXPIRED via per-row CAS without cross-node lock contention;
 * - redelivers unpublished approval outbox events past the grace window.
 */
@Component
public class StaleExecutionSweeper {

    private static final Logger log = LoggerFactory.getLogger(StaleExecutionSweeper.class);
    private static final int EXPIRY_BATCH_SIZE = 100;

    private final GuardrailProperties properties;
    private final IdempotencyKeyStore idempotencyKeyStore;
    private final RefundApprovalOrderRepository approvalRepository;
    private final ApprovalGateService approvalGateService;
    private final ApprovalWebhookNotifier webhookNotifier;
    private final TransactionTemplate txTemplate;

    public StaleExecutionSweeper(
            GuardrailProperties properties,
            IdempotencyKeyStore idempotencyKeyStore,
            RefundApprovalOrderRepository approvalRepository,
            ApprovalGateService approvalGateService,
            ApprovalWebhookNotifier webhookNotifier,
            PlatformTransactionManager transactionManager) {
        this.properties = properties;
        this.idempotencyKeyStore = idempotencyKeyStore;
        this.approvalRepository = approvalRepository;
        this.approvalGateService = approvalGateService;
        this.webhookNotifier = webhookNotifier;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    @Scheduled(
            initialDelayString = "${guardrail.recovery.sweep-interval-ms}",
            fixedDelayString = "${guardrail.recovery.sweep-interval-ms}")
    public void scheduledSweep() {
        sweep(Instant.now());
    }

    public SweepResult sweep(Instant now) {
        Instant cutoff = now.minus(Duration.ofMinutes(properties.recovery().staleAfterMinutes()));
        int suspendedKeys = idempotencyKeyStore.suspendStaleInProgress(cutoff, now);
        Integer frozenPayouts = txTemplate.execute(status -> approvalRepository.markStaleExecutionsUnknown(cutoff));
        int expiredApprovals = approvalGateService.expireOverduePendingApprovals(now, EXPIRY_BATCH_SIZE);
        int redelivered = webhookNotifier.republishUnpublished(
                now.minus(Duration.ofSeconds(properties.recovery().outboxGraceSeconds())));

        SweepResult result = new SweepResult(
                suspendedKeys,
                frozenPayouts == null ? 0 : frozenPayouts,
                expiredApprovals);
        if (result.suspendedIdempotencyKeys() > 0 || result.frozenPayouts() > 0) {
            log.warn("Froze stale in-flight requests for manual reconciliation: idempotencyKeys={}, payouts={}",
                    result.suspendedIdempotencyKeys(), result.frozenPayouts());
        }
        if (expiredApprovals > 0) {
            log.info("Expired {} overdue PENDING_APPROVAL request(s)", expiredApprovals);
        }
        if (redelivered > 0) {
            log.warn("Redelivered {} unpublished approval event(s)", redelivered);
        }
        return result;
    }

    public record SweepResult(
            int suspendedIdempotencyKeys,
            int frozenPayouts,
            int expiredApprovals
    ) {
    }
}
