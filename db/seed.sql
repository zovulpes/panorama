-- Только для отдельной учебной БД panorama_kt4 или panorama_kt4_test!
-- ВНИМАНИЕ: удаляет ранее существовавшие данные ради воспроизводимости тестов.
BEGIN;
TRUNCATE video_materials, order_stages, equipment_reservations,
    employee_assignments, orders, equipment, employees, clients
    RESTART IDENTITY CASCADE;

INSERT INTO clients (client_name, phone, email) VALUES
    ('Компания Сфера', '+7-900-100-00-01', 'office@sfera.test');
INSERT INTO employees (full_name, role, phone) VALUES
    ('Иван Петров', 'Оператор панорамной камеры', '+7-900-000-00-01'),
    ('Мария Иванова', 'Видеомонтажёр', '+7-900-000-00-02');
INSERT INTO equipment (equipment_name, equipment_type, inventory_number, condition) VALUES
    ('Панорамная камера', 'камера', 'CAM-001', 'исправно'),
    ('Штатив', 'штатив', 'TRI-001', 'исправно');
INSERT INTO orders (client_id, shooting_location, shooting_purpose, requested_date,
    planned_start, planned_end, video_format, duration_minutes, requirements, status)
VALUES (1, 'Москва', 'Обзор офиса', '2026-11-05 11:00:00',
    '2026-11-05 11:00:00', '2026-11-05 13:00:00', '4K', 5,
    'Короткое видео для сайта', 'запланирован');
INSERT INTO employee_assignments (order_id, employee_id, task_role, start_at, end_at)
VALUES (1, 1, 'Оператор панорамной камеры', '2026-11-05 11:00:00', '2026-11-05 13:00:00');
INSERT INTO equipment_reservations (order_id, equipment_id, reserved_from, reserved_to)
VALUES (1, 1, '2026-11-05 11:00:00', '2026-11-05 13:00:00');
INSERT INTO order_stages(order_id, stage_name, status, started_at)
VALUES (1, 'Планирование съёмки', 'в работе', '2026-11-05 11:00:00');
COMMIT;
