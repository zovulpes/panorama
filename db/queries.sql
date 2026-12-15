-- Выполнять после seed.sql и демонстрации Java Main.
-- Q1: заказы, клиент, стоимость и состояние.
SELECT o.order_id, c.client_name, o.video_format, o.status,
       o.estimated_price, o.deadline, o.planned_start, o.planned_end
FROM orders o JOIN clients c ON c.client_id = o.client_id
ORDER BY o.order_id;

-- Q2: пересечение для камеры 1 с интервалом 05.11 10:00-14:00.
-- По исходным данным ожидается одна конфликтующая бронь.
SELECT er.reservation_id, er.order_id, er.equipment_id,
       er.reserved_from, er.reserved_to
FROM equipment_reservations er
JOIN orders o ON o.order_id = er.order_id
WHERE er.equipment_id = 1 AND o.status <> 'отменён'
  AND er.reserved_from < TIMESTAMP '2026-11-05 14:00:00'
  AND er.reserved_to > TIMESTAMP '2026-11-05 10:00:00';

-- Q3: сколько назначений, бронирований и видеоматериалов у каждого заказа.
SELECT o.order_id,
  (SELECT count(*) FROM employee_assignments ea WHERE ea.order_id = o.order_id) AS staff,
  (SELECT count(*) FROM equipment_reservations er WHERE er.order_id = o.order_id) AS gear,
  (SELECT count(*) FROM video_materials vm WHERE vm.order_id = o.order_id) AS videos
FROM orders o ORDER BY o.order_id;

-- Q4: журнал изменения состояния заказа.
SELECT order_id, stage_name, status, started_at, finished_at
FROM order_stages ORDER BY order_id, stage_id;

-- Q5: контроль целостности: нулевое количество строк означает отсутствие нарушений.
SELECT 'assignments_without_order' AS check_name, count(*) AS found
FROM employee_assignments ea LEFT JOIN orders o ON o.order_id = ea.order_id WHERE o.order_id IS NULL
UNION ALL
SELECT 'reservations_without_order', count(*)
FROM equipment_reservations er LEFT JOIN orders o ON o.order_id = er.order_id WHERE o.order_id IS NULL;
