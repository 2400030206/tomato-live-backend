package in.tomato.live.dispatch;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
class DispatchOutbox {
    private final JdbcTemplate jdbc;

    void enqueue(UUID order) {
        jdbc.update("INSERT INTO dispatch_outbox (order_id) VALUES (?)", order);
    }

    void retryLater(UUID order, int delayMillis) {
        jdbc.update("""
                INSERT INTO dispatch_outbox (order_id, available_at)
                VALUES (?, clock_timestamp() + ? * INTERVAL '1 millisecond')
                """, order, delayMillis);
        jdbc.update("""
                UPDATE orders SET unmatched_since = clock_timestamp()
                WHERE id = ? AND unmatched_since IS NULL
                """, order);
    }

    void matched(UUID order) {
        jdbc.update("UPDATE orders SET unmatched_since = NULL WHERE id = ? AND unmatched_since IS NOT NULL", order);
    }

    // A short standalone transaction leases one event. Network I/O holds no SQL locks.
    Optional<Long> claim() {
        return jdbc.query("""
                UPDATE dispatch_outbox SET attempts = attempts + 1,
                    available_at = clock_timestamp() + INTERVAL '30 seconds'
                WHERE event_id = (
                    SELECT b.event_id FROM dispatch_outbox b JOIN order_status_history h
                        ON h.order_id = b.order_id AND h.status = 'READY'
                    WHERE b.available_at <= statement_timestamp()
                    ORDER BY date_trunc('second', b.available_at), h.changed_at, b.event_id
                    LIMIT 1 FOR UPDATE OF b SKIP LOCKED
                )
                RETURNING event_id
                """, (rs, row) -> rs.getLong(1)).stream().findFirst();
    }

    void confirmed(long event) {
        // Keep a confirmed event recoverable until the consumer commits its work.
        jdbc.update("UPDATE dispatch_outbox SET published_at = clock_timestamp() WHERE event_id = ?", event);
    }

    void failed(long event) {
        jdbc.update("""
                UPDATE dispatch_outbox SET available_at = clock_timestamp() + INTERVAL '2 seconds'
                WHERE event_id = ?
                """, event);
    }

    Optional<UUID> orderFor(long event) {
        return jdbc.query("SELECT order_id FROM dispatch_outbox WHERE event_id = ?",
                (rs, row) -> rs.getObject(1, UUID.class), event).stream().findFirst();
    }

    boolean consume(long event) {
        return jdbc.update("DELETE FROM dispatch_outbox WHERE event_id = ?", event) == 1;
    }

    void discard(UUID order) {
        jdbc.update("DELETE FROM dispatch_outbox WHERE order_id = ?", order);
    }
}
