package panorama.kt4;

import panorama.kt3.CostItem;
import panorama.kt3.Estimate;
import panorama.kt3.FourKProcessingRule;
import panorama.kt3.HighResolutionProcessingRule;
import panorama.kt3.ProcessingRule;
import panorama.kt3.ResourceRequest;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** JDBC-слой КТ4: бизнес-операции КТ3 с постоянным хранением в PostgreSQL. */
public final class JdbcStudioService {
    private static final Map<String, Set<String>> TRANSITIONS = Map.of(
            "новый", Set.of("согласован", "запланирован", "отменён"),
            "согласован", Set.of("запланирован", "отменён"),
            "запланирован", Set.of("съёмка", "завершён", "отменён"),
            "съёмка", Set.of("обработка", "отменён"),
            "обработка", Set.of("на проверке", "отменён"),
            "на проверке", Set.of("обработка", "завершён", "отменён"),
            "завершён", Set.of(),
            "отменён", Set.of());

    private final Map<String, ProcessingRule> rules = new LinkedHashMap<>();

    private record Booking(String type, long id, long orderId, LocalDateTime start, LocalDateTime end) { }
    public record OrderSnapshot(long id, String status, BigDecimal price, LocalDateTime deadline,
                                LocalDateTime plannedStart, LocalDateTime plannedEnd) { }

    public JdbcStudioService() {
        for (ProcessingRule rule : List.of(new FourKProcessingRule(),
                new HighResolutionProcessingRule("6K"), new HighResolutionProcessingRule("8K"))) {
            rules.put(rule.getFormat(), rule);
        }
    }

    /** Операция 1. Клиент и заказ создаются в одной транзакции. */
    public long registerRequest(String name, String phone, String email, String location, String purpose,
                                LocalDateTime requested, String format, int duration, String requirements)
            throws SQLException {
        if (blank(name) || blank(phone) || blank(location) || requested == null || blank(format)
                || duration <= 0 || blank(requirements)) {
            throw new IllegalArgumentException("Заполните обязательные поля заявки");
        }
        try (Connection con = Database.connect()) {
            con.setAutoCommit(false);
            try {
                long clientId;
                try (PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO clients(client_name, phone, email) VALUES (?, ?, ?) " +
                        "ON CONFLICT (phone) DO UPDATE SET client_name = clients.client_name " +
                        "RETURNING client_id")) {
                    ps.setString(1, name);
                    ps.setString(2, phone);
                    ps.setString(3, email);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next(); clientId = rs.getLong(1);
                    }
                }
                long orderId;
                try (PreparedStatement ps = con.prepareStatement(
                        "INSERT INTO orders(client_id, shooting_location, shooting_purpose, requested_date, " +
                        "video_format, duration_minutes, requirements) VALUES(?, ?, ?, ?, ?, ?, ?) RETURNING order_id")) {
                    ps.setLong(1, clientId);
                    ps.setString(2, location);
                    ps.setString(3, purpose);
                    ps.setTimestamp(4, Timestamp.valueOf(requested));
                    ps.setString(5, format);
                    ps.setInt(6, duration);
                    ps.setString(7, requirements);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next(); orderId = rs.getLong(1);
                    }
                }
                // Исторический сценарий КТ3 использует даты ноября; для обычных новых заявок - текущее время.
                LocalDateTime registrationTime = requested.isBefore(LocalDateTime.now())
                        ? requested.minusDays(2) : LocalDateTime.now();
                insertStage(con, orderId, "Регистрация заявки", "в работе", registrationTime, null);
                con.commit();
                return orderId;
            } catch (SQLException | RuntimeException e) {
                con.rollback(); throw e;
            }
        }
    }

    /** Алгоритм 1 КТ2: перебор запрошенных ресурсов и всех интервалов занятости, O(n*m). */
    public boolean checkResourceAvailability(List<ResourceRequest> resources, long currentOrderId,
                                              LocalDateTime start, LocalDateTime end) throws SQLException {
        validateInterval(start, end);
        checkResourceRequests(resources);
        try (Connection con = Database.connect()) {
            return isAvailable(con, resources, currentOrderId, start, end);
        }
    }

    private boolean isAvailable(Connection con, List<ResourceRequest> resources, long excluded,
                                LocalDateTime start, LocalDateTime end) throws SQLException {
        List<Booking> all = new ArrayList<>();
        String sql = "SELECT 'employee' AS kind, ea.employee_id, ea.order_id, ea.start_at, ea.end_at " +
                "FROM employee_assignments ea JOIN orders o ON o.order_id = ea.order_id " +
                "WHERE o.status <> 'отменён' UNION ALL " +
                "SELECT 'equipment', er.equipment_id, er.order_id, er.reserved_from, er.reserved_to " +
                "FROM equipment_reservations er JOIN orders o ON o.order_id = er.order_id " +
                "WHERE o.status <> 'отменён'";
        try (PreparedStatement ps = con.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                all.add(new Booking(rs.getString(1), rs.getLong(2), rs.getLong(3),
                        rs.getTimestamp(4).toLocalDateTime(), rs.getTimestamp(5).toLocalDateTime()));
            }
        }
        // Вложенные циклы сохранены намеренно, чтобы алгоритм КТ2 был сопоставим.
        for (ResourceRequest resource : resources) {
            for (Booking booking : all) {
                if (!resource.resourceType().equals(booking.type)
                        || resource.resourceId() != booking.id || booking.orderId == excluded) continue;
                if (start.isBefore(booking.end) && booking.start.isBefore(end)) return false;
            }
        }
        return true;
    }

    /** Алгоритм 2 КТ2: два последовательных цикла, O(n+m) без учёта запросов БД. */
    public Estimate calculateOrderCost(long orderId, List<CostItem> staff, List<CostItem> assets,
                                       BigDecimal videoRate, LocalDateTime shootingEnd) throws SQLException {
        Objects.requireNonNull(staff, "staff");
        Objects.requireNonNull(assets, "assets");
        requireNonNegative(videoRate, "Тариф обработки");
        Objects.requireNonNull(shootingEnd, "shootingEnd");
        try (Connection con = Database.connect()) {
            con.setAutoCommit(false);
            try {
                int duration;
                String format;
                try (PreparedStatement ps = con.prepareStatement(
                        "SELECT duration_minutes, video_format FROM orders WHERE order_id = ? FOR UPDATE")) {
                    ps.setLong(1, orderId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new IllegalArgumentException("Заказ не найден: " + orderId);
                        duration = rs.getInt(1); format = rs.getString(2);
                    }
                }
                ProcessingRule rule = rules.get(format);
                if (rule == null) throw new IllegalArgumentException("Неизвестный формат видео: " + format);
                BigDecimal total = videoRate.multiply(BigDecimal.valueOf(duration));
                for (CostItem cost : staff) {
                    validateCost(cost);
                    requireExists(con, "employees", "employee_id", cost.resourceId());
                    total = total.add(cost.hours().multiply(cost.hourlyRate()));
                }
                for (CostItem cost : assets) {
                    validateCost(cost);
                    requireExists(con, "equipment", "equipment_id", cost.resourceId());
                    total = total.add(cost.hours().multiply(cost.hourlyRate()));
                }
                BigDecimal price = total.setScale(2, RoundingMode.HALF_UP);
                LocalDateTime deadline = rule.calculateDeadline(shootingEnd, duration);
                try (PreparedStatement ps = con.prepareStatement(
                        "UPDATE orders SET estimated_price = ?, deadline = ? WHERE order_id = ?")) {
                    ps.setBigDecimal(1, price);
                    ps.setTimestamp(2, Timestamp.valueOf(deadline));
                    ps.setLong(3, orderId);
                    ps.executeUpdate();
                }
                con.commit();
                return new Estimate(price, deadline);
            } catch (SQLException | RuntimeException e) {
                con.rollback(); throw e;
            }
        }
    }

    /** Операция 3. Смена статуса и ведение истории этапов атомарны. */
    public void updateOrderStatus(long orderId, String next, String stageName, LocalDateTime when) throws SQLException {
        if (blank(next) || blank(stageName) || when == null)
            throw new IllegalArgumentException("Некорректный статус, этап или время");
        try (Connection con = Database.connect()) {
            con.setAutoCommit(false);
            try {
                updateStatus(con, orderId, next, stageName, when);
                con.commit();
            } catch (SQLException | RuntimeException e) {
                con.rollback(); throw e;
            }
        }
    }

    private void updateStatus(Connection con, long id, String next, String stageName,
                              LocalDateTime when) throws SQLException {
        String old;
        try (PreparedStatement ps = con.prepareStatement(
                "SELECT status FROM orders WHERE order_id = ? FOR UPDATE")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalArgumentException("Заказ не найден: " + id);
                old = rs.getString(1);
            }
        }
        if (!TRANSITIONS.getOrDefault(old, Set.of()).contains(next))
            throw new IllegalStateException("Недопустимый переход: " + old + " -> " + next);
        try (PreparedStatement ps = con.prepareStatement(
                "UPDATE order_stages SET finished_at = ?, status = 'завершён' " +
                "WHERE order_id = ? AND finished_at IS NULL")) {
            ps.setTimestamp(1, Timestamp.valueOf(when)); ps.setLong(2, id); ps.executeUpdate();
        }
        try (PreparedStatement ps = con.prepareStatement("UPDATE orders SET status = ? WHERE order_id = ?")) {
            ps.setString(1, next); ps.setLong(2, id); ps.executeUpdate();
        }
        boolean terminal = "завершён".equals(next) || "отменён".equals(next);
        insertStage(con, id, stageName, terminal ? "завершён" : "в работе", when, terminal ? when : null);
    }

    /** Операция 4. Проверка и резервирование ресурсов - одна транзакция с блокировками строк. */
    public void planOrder(long id, List<Integer> employeeIds, List<Integer> equipmentIds,
                          LocalDateTime start, LocalDateTime end) throws SQLException {
        validateInterval(start, end);
        Objects.requireNonNull(employeeIds, "employeeIds");
        Objects.requireNonNull(equipmentIds, "equipmentIds");
        if (employeeIds.isEmpty() || equipmentIds.isEmpty()
                || employeeIds.size() != Set.copyOf(employeeIds).size()
                || equipmentIds.size() != Set.copyOf(equipmentIds).size())
            throw new IllegalArgumentException("Ресурсы нужны без повторов");
        try (Connection con = Database.connect()) {
            con.setAutoCommit(false);
            try {
                // Одинаковый порядок блокировок снижает риск взаимных блокировок.
                lockIds(con, "employees", "employee_id", employeeIds);
                lockIds(con, "equipment", "equipment_id", equipmentIds);
                String status;
                try (PreparedStatement ps = con.prepareStatement(
                        "SELECT status FROM orders WHERE order_id = ? FOR UPDATE")) {
                    ps.setLong(1, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new IllegalArgumentException("Заказ не найден: " + id);
                        status = rs.getString(1);
                    }
                }
                if (!Set.of("новый", "согласован").contains(status))
                    throw new IllegalStateException("Заказ уже запланирован или закрыт");
                try (PreparedStatement ps = con.prepareStatement(
                        "SELECT (SELECT count(*) FROM employee_assignments WHERE order_id = ?) + " +
                        "(SELECT count(*) FROM equipment_reservations WHERE order_id = ?)")) {
                    ps.setLong(1, id); ps.setLong(2, id);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        if (rs.getInt(1) != 0) throw new IllegalStateException("Повторное резервирование запрещено");
                    }
                }
                List<ResourceRequest> requested = new ArrayList<>();
                for (int staffId : employeeIds) requested.add(new ResourceRequest("employee", staffId));
                for (int assetId : equipmentIds) requested.add(new ResourceRequest("equipment", assetId));
                if (!isAvailable(con, requested, id, start, end))
                    throw new IllegalStateException("Конфликт расписания: ресурсы уже заняты");
                for (int staffId : employeeIds) {
                    try (PreparedStatement ps = con.prepareStatement(
                            "INSERT INTO employee_assignments(order_id, employee_id, task_role, start_at, end_at) " +
                            "SELECT ?, employee_id, role, ?, ? FROM employees WHERE employee_id = ?")) {
                        ps.setLong(1, id); ps.setTimestamp(2, Timestamp.valueOf(start));
                        ps.setTimestamp(3, Timestamp.valueOf(end)); ps.setInt(4, staffId);
                        if (ps.executeUpdate() != 1) throw new IllegalArgumentException("Сотрудник не найден: " + staffId);
                    }
                }
                for (int assetId : equipmentIds) {
                    try (PreparedStatement ps = con.prepareStatement(
                            "INSERT INTO equipment_reservations(order_id, equipment_id, reserved_from, reserved_to) " +
                            "VALUES (?, ?, ?, ?)")) {
                        ps.setLong(1, id); ps.setInt(2, assetId);
                        ps.setTimestamp(3, Timestamp.valueOf(start)); ps.setTimestamp(4, Timestamp.valueOf(end));
                        ps.executeUpdate();
                    }
                }
                try (PreparedStatement ps = con.prepareStatement(
                        "UPDATE orders SET planned_start = ?, planned_end = ? WHERE order_id = ?")) {
                    ps.setTimestamp(1, Timestamp.valueOf(start));
                    ps.setTimestamp(2, Timestamp.valueOf(end)); ps.setLong(3, id); ps.executeUpdate();
                }
                updateStatus(con, id, "запланирован", "Планирование съёмки", start);
                con.commit();
            } catch (SQLException | RuntimeException e) {
                con.rollback(); throw e;
            }
        }
    }

    public void addVideoMaterial(long id, String type, String path, LocalDateTime created,
                                 String quality) throws SQLException {
        if (blank(type) || blank(path) || blank(quality) || created == null)
            throw new IllegalArgumentException("Не заполнены поля видеоматериала");
        try (Connection con = Database.connect(); PreparedStatement ps = con.prepareStatement(
                "INSERT INTO video_materials(order_id, material_type, storage_path, created_at, quality_status) " +
                "VALUES (?, ?, ?, ?, ?)")) {
            ps.setLong(1, id); ps.setString(2, type); ps.setString(3, path);
            ps.setTimestamp(4, Timestamp.valueOf(created)); ps.setString(5, quality);
            ps.executeUpdate();
        }
    }

    public OrderSnapshot getOrder(long id) throws SQLException {
        try (Connection con = Database.connect(); PreparedStatement ps = con.prepareStatement(
                "SELECT status, estimated_price, deadline, planned_start, planned_end " +
                "FROM orders WHERE order_id = ?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalArgumentException("Заказ не найден: " + id);
                return new OrderSnapshot(id, rs.getString(1), rs.getBigDecimal(2),
                        getTime(rs, 3), getTime(rs, 4), getTime(rs, 5));
            }
        }
    }

    public long countForOrder(String name, long orderId) throws SQLException {
        String table = switch (name) {
            case "employee_assignments" -> "employee_assignments";
            case "equipment_reservations" -> "equipment_reservations";
            case "video_materials" -> "video_materials";
            case "order_stages" -> "order_stages";
            default -> throw new IllegalArgumentException("Недопустимое имя таблицы");
        };
        try (Connection con = Database.connect(); PreparedStatement ps = con.prepareStatement(
                "SELECT count(*) FROM " + table + " WHERE order_id = ?")) {
            ps.setLong(1, orderId);
            try (ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getLong(1); }
        }
    }

    public Long findOrderForClient(String phone, LocalDateTime requested) throws SQLException {
        try (Connection con = Database.connect(); PreparedStatement ps = con.prepareStatement(
                "SELECT o.order_id FROM orders o JOIN clients c ON c.client_id = o.client_id " +
                "WHERE c.phone = ? AND o.requested_date = ? ORDER BY o.order_id LIMIT 1")) {
            ps.setString(1, phone); ps.setTimestamp(2, Timestamp.valueOf(requested));
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : null; }
        }
    }

    private static void lockIds(Connection con, String table, String column, List<Integer> ids) throws SQLException {
        for (int id : ids.stream().sorted(Comparator.naturalOrder()).toList()) {
            requireExists(con, table, column, id, true);
        }
    }
    private static void requireExists(Connection con, String table, String column, long id) throws SQLException {
        requireExists(con, table, column, id, false);
    }
    private static void requireExists(Connection con, String table, String column, long id, boolean lock)
            throws SQLException {
        // Названия таблиц передаются только из фиксированных констант исходного кода.
        String sql = "SELECT 1 FROM " + table + " WHERE " + column + " = ?" + (lock ? " FOR UPDATE" : "");
        try (PreparedStatement ps = con.prepareStatement(sql)) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalArgumentException("Ресурс не найден: " + table + ", id=" + id);
            }
        }
    }
    private static void insertStage(Connection con, long id, String name, String status,
                                    LocalDateTime at, LocalDateTime finished) throws SQLException {
        try (PreparedStatement ps = con.prepareStatement(
                "INSERT INTO order_stages(order_id, stage_name, status, started_at, finished_at) " +
                "VALUES (?, ?, ?, ?, ?)")) {
            ps.setLong(1, id); ps.setString(2, name); ps.setString(3, status);
            ps.setTimestamp(4, Timestamp.valueOf(at));
            if (finished == null) ps.setNull(5, java.sql.Types.TIMESTAMP);
            else ps.setTimestamp(5, Timestamp.valueOf(finished));
            ps.executeUpdate();
        }
    }
    private static LocalDateTime getTime(ResultSet rs, int col) throws SQLException {
        Timestamp ts = rs.getTimestamp(col); return ts == null ? null : ts.toLocalDateTime();
    }
    private static boolean blank(String s) { return s == null || s.isBlank(); }
    private static void validateInterval(LocalDateTime start, LocalDateTime end) {
        if (start == null || end == null || !start.isBefore(end))
            throw new IllegalArgumentException("Начало интервала должно быть раньше конца");
    }
    private static void checkResourceRequests(List<ResourceRequest> resources) {
        Objects.requireNonNull(resources, "resources");
        for (ResourceRequest r : resources) {
            if (r == null || r.resourceId() <= 0 ||
                    !("employee".equals(r.resourceType()) || "equipment".equals(r.resourceType())))
                throw new IllegalArgumentException("Некорректный ресурс");
        }
    }
    private static void requireNonNegative(BigDecimal v, String field) {
        if (v == null || v.signum() < 0) throw new IllegalArgumentException(field + " должен быть неотрицательным");
    }
    private static void validateCost(CostItem item) {
        Objects.requireNonNull(item, "CostItem");
        if (item.resourceId() <= 0) throw new IllegalArgumentException("Некорректный идентификатор ресурса");
        requireNonNegative(item.hours(), "Часы");
        requireNonNegative(item.hourlyRate(), "Тариф");
    }
}
