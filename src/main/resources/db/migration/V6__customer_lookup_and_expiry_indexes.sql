-- Indexes for scheduled PENDING_APPROVAL expiration sweeps and customer-scoped refundable order lookups.

CREATE INDEX idx_approval_status_expires
    ON refund_approval_order (status, expires_at);

CREATE INDEX idx_invoice_customer_email
    ON settlement_invoice_item (customer_email);
