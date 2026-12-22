ALTER TABLE cashback_installations ADD COLUMN widget_paused_generation BIGINT NULL;

ALTER TABLE cashback_credits ADD KEY idx_cashback_dashboard_grants (client_id, store_id, generation, granted_at);
ALTER TABLE cashback_redemptions ADD KEY idx_cashback_dashboard_redemptions
    (client_id, store_id, generation, state, coupon_closed_at);
