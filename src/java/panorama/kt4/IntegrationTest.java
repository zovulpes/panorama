package panorama.kt4;

import panorama.kt3.CostItem;
import panorama.kt3.Estimate;
import panorama.kt3.ResourceRequest;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;

/** Выполняется только на отдельной panorama_kt4_test после schema.sql и seed.sql. */
public final class IntegrationTest {
    private static int passed;
    private static final LocalDateTime D = LocalDateTime.of(2026, 11, 5, 10, 0);
    private static final LocalDateTime START = LocalDateTime.of(2026, 11, 5, 15, 0);
    private static final LocalDateTime END = LocalDateTime.of(2026, 11, 5, 19, 0);
    private static final List<ResourceRequest> RESOURCES = List.of(
            new ResourceRequest("employee", 1), new ResourceRequest("employee", 2),
            new ResourceRequest("equipment", 1), new ResourceRequest("equipment", 2));

    private static void test(String id, boolean result) {
        if (!result) throw new AssertionError("FAILED " + id);
        ++passed;
        System.out.println("PASS " + id);
    }

    private static void fails(String id, ThrowingAction action) throws Exception {
        try { action.run(); throw new AssertionError("FAILED " + id + ": ожидалась ошибка"); }
        catch (IllegalArgumentException | IllegalStateException expected) { test(id, true); }
    }
    private interface ThrowingAction { void run() throws Exception; }
    private static long count(String table) throws SQLException {
        String sql = switch (table) {
            case "orders" -> "SELECT count(*) FROM orders";
            case "clients" -> "SELECT count(*) FROM clients";
            default -> throw new IllegalArgumentException("Недопустимая таблица");
        };
        try (Connection c = Database.connect(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) { rs.next(); return rs.getLong(1); }
    }

    public static void main(String[] args) throws Exception {
        if (!"YES".equals(System.getenv("PANORAMA_ALLOW_DB_TESTS"))
                || !Database.url().matches("^jdbc:postgresql://[^/]+/panorama_kt4_test(?:\\?.*)?$")) {
            throw new IllegalStateException(
                    "Тесты можно запускать только для panorama_kt4_test с PANORAMA_ALLOW_DB_TESTS=YES");
        }
        JdbcStudioService studio = new JdbcStudioService();
        test("T01_busy", !studio.checkResourceAvailability(RESOURCES, -1, D, D.plusHours(4)));
        test("T02_boundary", studio.checkResourceAvailability(RESOURCES, -1,
                D.plusHours(3), D.plusHours(4)));
        fails("T03_interval_error", () -> studio.checkResourceAvailability(RESOURCES, -1, D, D));
        long beforeOrders = count("orders");
        long beforeClients = count("clients");
        fails("T04_registration_error", () -> studio.registerRequest("", "+7-900-100-00-09",
                null, "Москва", "Тест", D, "4K", 10, "Тест"));
        test("T05_no_partial_write", count("orders") == beforeOrders && count("clients") == beforeClients);
        long id = studio.registerRequest("Компания Панорама", "+7-900-100-00-02",
                "video@panorama.test", "Москва, выставочный зал", "Виртуальная экскурсия",
                D, "4K", 10, "Панорамное видео 360 градусов длительностью 10 минут");
        test("T06_registered_and_persisted", id > 1 && "новый".equals(studio.getOrder(id).status()));
        fails("T07_invalid_status", () -> studio.updateOrderStatus(id, "завершён", "Передача", D));
        test("T08_invalid_status_not_written", "новый".equals(studio.getOrder(id).status()));
        Estimate cost = studio.calculateOrderCost(id,
                List.of(new CostItem(1, new BigDecimal("4"), new BigDecimal("1200")),
                        new CostItem(2, new BigDecimal("3"), new BigDecimal("900"))),
                List.of(new CostItem(1, new BigDecimal("4"), new BigDecimal("500")),
                        new CostItem(2, new BigDecimal("4"), new BigDecimal("150"))),
                new BigDecimal("250"), END);
        test("T09_price", new BigDecimal("12600.00").compareTo(cost.estimatedPrice()) == 0);
        test("T10_deadline", LocalDateTime.of(2026, 11, 5, 21, 20).equals(studio.getOrder(id).deadline()));
        fails("T11_invalid_price_no_write", () -> studio.calculateOrderCost(id, List.of(), List.of(),
                new BigDecimal("-1"), END));
        test("T12_price_still_saved", new BigDecimal("12600.00").compareTo(studio.getOrder(id).price()) == 0);
        studio.updateOrderStatus(id, "согласован", "Согласование", D.minusDays(1));
        fails("T13_conflicting_booking", () -> studio.planOrder(id, List.of(1, 2), List.of(1, 2), D, D.plusHours(4)));
        test("T14_rollback_after_conflict", studio.countForOrder("employee_assignments", id) == 0
                && studio.countForOrder("equipment_reservations", id) == 0);
        studio.planOrder(id, List.of(1, 2), List.of(1, 2), START, END);
        test("T15_planned", "запланирован".equals(studio.getOrder(id).status())
                && studio.countForOrder("employee_assignments", id) == 2
                && studio.countForOrder("equipment_reservations", id) == 2);
        fails("T16_no_double_booking", () -> studio.planOrder(id, List.of(1, 2), List.of(1, 2), START, END));
        studio.addVideoMaterial(id, "готовый", "videos/test/final.mp4", END.plusHours(2), "проверен");
        studio.updateOrderStatus(id, "завершён", "Передача результата", END.plusHours(3));
        JdbcStudioService second = new JdbcStudioService();
        test("T17_persistence_new_connection", "завершён".equals(second.getOrder(id).status())
                && second.countForOrder("video_materials", id) == 1);
        fails("T18_terminal_status", () -> second.updateOrderStatus(id, "согласован", "Возврат", END.plusHours(4)));
        test("T19_terminal_unchanged", "завершён".equals(second.getOrder(id).status()));
        System.out.println("ALL PASS: " + passed + " checks; order=" + id);
    }
}
