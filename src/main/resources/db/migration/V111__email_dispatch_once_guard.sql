CREATE TABLE email_dispatch_once_guard (
    store_id BIGINT NOT NULL,
    email_type VARCHAR(64) NOT NULL,
    source_key VARCHAR(120) NULL,
    reserved_at TIMESTAMP(6) NOT NULL,
    dispatched_at TIMESTAMP(6) NULL,
    PRIMARY KEY (store_id, email_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Backfill historical automated sends as already DISPATCHED so no previously sent (store_id, email_type) can ever be sent again.
-- Aggregate nullable timestamps as DATETIME(6) so MySQL strict mode can use the creation date when all send dates are NULL.
INSERT INTO email_dispatch_once_guard (store_id, email_type, source_key, reserved_at, dispatched_at)
SELECT o.store_id, CONCAT('ACTIVATION_', o.step), CONCAT('activation:', MIN(o.id)),
       COALESCE(MIN(CAST(o.sent_at AS DATETIME(6))), MIN(o.created_at)),
       COALESCE(MIN(CAST(o.sent_at AS DATETIME(6))), MIN(o.created_at))
FROM nc39_activation_email_outbox o
WHERE o.step IN ('D3', 'D7', 'D11', 'D15')
  AND o.state IN ('SENT', 'CLAIMED', 'REVIEW', 'SIMULATED', 'FAILED')
  AND NOT EXISTS (
      SELECT 1 FROM email_dispatch_once_guard g
      WHERE g.store_id = o.store_id AND g.email_type = CONCAT('ACTIVATION_', o.step)
  )
GROUP BY o.store_id, o.step;

INSERT INTO email_dispatch_once_guard (store_id, email_type, source_key, reserved_at, dispatched_at)
SELECT c.store_id, CONCAT('WINBACK_', e.step), CONCAT('winback:', MIN(e.id)),
       COALESCE(MIN(CAST(e.sent_at AS DATETIME(6))), MIN(e.created_at)),
       COALESCE(MIN(CAST(e.sent_at AS DATETIME(6))), MIN(e.created_at))
FROM winback_emails e
JOIN winback_campaigns c ON c.id = e.campaign_id
WHERE (e.sent_at IS NOT NULL OR e.status IN ('SENT', 'SENDING', 'DELIVERED', 'FAILED'))
  AND NOT EXISTS (
      SELECT 1 FROM email_dispatch_once_guard g
      WHERE g.store_id = c.store_id AND g.email_type = CONCAT('WINBACK_', e.step)
  )
GROUP BY c.store_id, e.step;

INSERT INTO email_dispatch_once_guard (store_id, email_type, source_key, reserved_at, dispatched_at)
SELECT r.store_id, 'RENEWAL_FAILURE', CONCAT('renewal:', MIN(r.id)),
       COALESCE(MIN(CAST(r.completed_at AS DATETIME(6))), MIN(r.created_at)),
       COALESCE(MIN(CAST(r.completed_at AS DATETIME(6))), MIN(r.created_at))
FROM renewal_failure_emails r
WHERE r.state IN ('SENT', 'CLAIMED', 'REVIEW')
  AND NOT EXISTS (
      SELECT 1 FROM email_dispatch_once_guard g
      WHERE g.store_id = r.store_id AND g.email_type = 'RENEWAL_FAILURE'
  )
GROUP BY r.store_id;

INSERT INTO email_dispatch_once_guard (store_id, email_type, source_key, reserved_at, dispatched_at)
SELECT p.store_id, 'CONFIGURATION_PAUSE', CONCAT('pause:', MIN(p.id)),
       COALESCE(MIN(CAST(p.completed_at AS DATETIME(6))), MIN(p.created_at)),
       COALESCE(MIN(CAST(p.completed_at AS DATETIME(6))), MIN(p.created_at))
FROM configuration_pause_emails p
WHERE p.state IN ('SENT', 'CLAIMED', 'REVIEW')
  AND NOT EXISTS (
      SELECT 1 FROM email_dispatch_once_guard g
      WHERE g.store_id = p.store_id AND g.email_type = 'CONFIGURATION_PAUSE'
  )
GROUP BY p.store_id;

INSERT INTO email_dispatch_once_guard (store_id, email_type, source_key, reserved_at, dispatched_at)
SELECT h.store_id, h.category, MIN(h.source_key), MIN(h.attempted_at), MIN(h.attempted_at)
FROM store_email_history h
WHERE (h.category LIKE 'ACTIVATION_%'
    OR h.category LIKE 'WINBACK_%'
    OR h.category IN ('RENEWAL_FAILURE', 'CONFIGURATION_PAUSE'))
  AND NOT EXISTS (
      SELECT 1 FROM email_dispatch_once_guard g
      WHERE g.store_id = h.store_id AND g.email_type = h.category
  )
GROUP BY h.store_id, h.category;
