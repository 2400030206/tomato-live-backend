package in.tomato.live.order;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.stream.IntStream;

@Repository
@RequiredArgsConstructor
public class OrderRepository {
    private final JdbcTemplate jdbc;

    public record Order(UUID id, UUID customerId, UUID restaurantId, BigDecimal total,
                        String deliveryAddress, OrderStatus status, String fingerprint) {}

    private static final RowMapper<Order> ROW = (rs, row) -> new Order(
            rs.getObject("id", UUID.class), rs.getObject("customer_id", UUID.class),
            rs.getObject("restaurant_id", UUID.class), rs.getBigDecimal("total"),
            rs.getString("delivery_address"), OrderStatus.valueOf(rs.getString("status")),
            rs.getString("request_fingerprint"));

    boolean insert(UUID id, UUID customer, String key, String fingerprint, CreateOrderRequest request) {
        var destination = request.deliveryLocation();
        int inserted = jdbc.update("""
                INSERT INTO orders (id, customer_id, restaurant_id, idempotency_key,
                                    request_fingerprint, total, delivery_address, delivery_latitude, delivery_longitude, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'PLACED') ON CONFLICT DO NOTHING
                """, id, customer, request.restaurantId(), key, fingerprint, request.total(), request.deliveryAddress(),
                destination == null ? null : destination.lat(), destination == null ? null : destination.lng());
        if (inserted == 0) {
            return false;
        }
        var items = request.items();
        if (!items.isEmpty()) {
            jdbc.batchUpdate("""
                    INSERT INTO order_items (order_id, line_no, name, quantity, unit_price)
                    VALUES (?, ?, ?, ?, ?)
                    """, IntStream.range(0, items.size()).mapToObj(i -> {
                var item = items.get(i);
                return new Object[]{id, i, item.name(), item.quantity(), item.unitPrice()};
            }).toList());
        }
        recordChange(id, OrderStatus.PLACED, customer);
        return true;
    }

    Order lockByKey(UUID customer, String key) {
        return jdbc.queryForObject("""
                SELECT * FROM orders WHERE customer_id = ? AND idempotency_key = ? FOR UPDATE
                """, ROW, customer, key);
    }

    Order find(UUID id) {
        return jdbc.query("SELECT * FROM orders WHERE id = ?", ROW, id)
                .stream().findFirst().orElseThrow(OrderRepository::missing);
    }

    public Order lock(UUID id) {
        return jdbc.query("SELECT * FROM orders WHERE id = ? FOR UPDATE", ROW, id)
                .stream().findFirst().orElseThrow(OrderRepository::missing);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
    }

    void changeStatus(UUID order, OrderStatus status, UUID actor) {
        jdbc.update("UPDATE orders SET status = ? WHERE id = ?", status.name(), order);
        recordChange(order, status, actor);
    }

    private void recordChange(UUID order, OrderStatus status, UUID actor) {
        jdbc.update("INSERT INTO order_status_history (order_id, status, changed_by) VALUES (?, ?, ?)",
                order, status.name(), actor);
    }

    boolean isPaid(UUID id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM payment_events WHERE order_id = ?)", Boolean.class, id));
    }

    OrderResponse response(Order order) {
        var items = jdbc.query("""
                SELECT name, quantity, unit_price FROM order_items WHERE order_id = ? ORDER BY line_no
                """, (rs, n) -> new CreateOrderRequest.Item(rs.getString("name"), rs.getInt("quantity"),
                rs.getBigDecimal("unit_price")), order.id());
        var history = jdbc.query("""
                SELECT status, changed_by, changed_at FROM order_status_history WHERE order_id = ? ORDER BY sequence_no
                """, (rs, n) -> new OrderResponse.Change(OrderStatus.valueOf(rs.getString("status")),
                rs.getObject("changed_by", UUID.class), rs.getTimestamp("changed_at").toInstant()), order.id());
        return new OrderResponse(order.id(), order.status(), order.total(), isPaid(order.id()),
                order.customerId(), order.restaurantId(), order.deliveryAddress(), items, history);
    }
}
