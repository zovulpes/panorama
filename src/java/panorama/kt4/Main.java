package panorama.kt4;

import panorama.kt3.CostItem;
import panorama.kt3.Estimate;
import panorama.kt3.ResourceRequest;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Демонстрация без консольного ввода: один запуск создаёт заказ, повторный читает его из БД. */
public final class Main {
    private static BigDecimal d(String x) { return new BigDecimal(x); }
    private static final LocalDateTime REQUESTED = LocalDateTime.of(2026, 11, 5, 10, 0);

    public static void main(String[] args) throws Exception {
        JdbcStudioService studio = new JdbcStudioService();
        Long previous = studio.findOrderForClient("+7-900-100-00-02", REQUESTED);
        if (previous != null) {
            JdbcStudioService.OrderSnapshot saved = studio.getOrder(previous);
            System.out.println("Повторный запуск: заказ №" + previous + " прочитан из PostgreSQL");
            System.out.println("Сохранённый статус: " + saved.status());
            System.out.println("Сохранённая стоимость: " + saved.price() + " руб.");
            System.out.println("Число видеоматериалов: " + studio.countForOrder("video_materials", previous));
            return;
        }
        long id = studio.registerRequest("Компания Панорама", "+7-900-100-00-02",
                "video@panorama.test", "Москва, выставочный зал", "Виртуальная экскурсия",
                REQUESTED, "4K", 10, "Панорамное видео 360 градусов длительностью 10 минут");
        System.out.println("Заказ №" + id + " зарегистрирован. Статус: " + studio.getOrder(id).status());
        List<ResourceRequest> resources = List.of(new ResourceRequest("employee", 1),
                new ResourceRequest("employee", 2), new ResourceRequest("equipment", 1),
                new ResourceRequest("equipment", 2));
        LocalDateTime start1 = LocalDateTime.of(2026, 11, 5, 10, 0);
        LocalDateTime end1 = LocalDateTime.of(2026, 11, 5, 14, 0);
        LocalDateTime start2 = LocalDateTime.of(2026, 11, 5, 15, 0);
        LocalDateTime end2 = LocalDateTime.of(2026, 11, 5, 19, 0);
        System.out.println("05.11 10:00-14:00: ресурсы доступны? " +
                (studio.checkResourceAvailability(resources, id, start1, end1) ? "да" : "нет"));
        System.out.println("05.11 15:00-19:00: ресурсы доступны? " +
                (studio.checkResourceAvailability(resources, id, start2, end2) ? "да" : "нет"));
        Estimate cost = studio.calculateOrderCost(id,
                List.of(new CostItem(1, d("4"), d("1200")), new CostItem(2, d("3"), d("900"))),
                List.of(new CostItem(1, d("4"), d("500")), new CostItem(2, d("4"), d("150"))),
                d("250"), end2);
        System.out.println("Предварительная стоимость: " + cost.estimatedPrice() + " руб.");
        System.out.println("Ориентировочный срок: " +
                cost.deadline().format(DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")));
        studio.updateOrderStatus(id, "согласован", "Согласование условий", start2.minusDays(1));
        studio.planOrder(id, List.of(1, 2), List.of(1, 2), start2, end2);
        System.out.println("После резервирования статус: " + studio.getOrder(id).status());
        studio.addVideoMaterial(id, "исходный", "videos/order2/raw.mp4", end2, "не проверен");
        studio.addVideoMaterial(id, "готовый", "videos/order2/final.mp4",
                LocalDateTime.of(2026, 11, 5, 21, 0), "проверен");
        studio.updateOrderStatus(id, "завершён", "Передача результата",
                LocalDateTime.of(2026, 11, 5, 21, 10));
        System.out.println("Итоговый статус: " + studio.getOrder(id).status());
        System.out.println("Назначений сотрудников: " + studio.countForOrder("employee_assignments", id)
                + "; резервирований оборудования: " + studio.countForOrder("equipment_reservations", id));
        System.out.println("Видеоматериалов по заказу: " + studio.countForOrder("video_materials", id));
    }
}
