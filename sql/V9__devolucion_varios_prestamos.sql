-- Ejecutar antes de desplegar el backend: producción usa ddl-auto=validate.
-- Una devolución puede saldar varios préstamos; lo devuelto se reparte del más antiguo al más nuevo.
-- prestamo_origen_id se mantiene con el préstamo más antiguo de la devolución.
\set ON_ERROR_STOP on
BEGIN;
CREATE TABLE IF NOT EXISTS transaccion_prestamo_origen (
    transaccion_id bigint NOT NULL REFERENCES transaccion(id),
    prestamo_id    bigint NOT NULL REFERENCES transaccion(id),
    PRIMARY KEY (transaccion_id, prestamo_id)
);
CREATE INDEX IF NOT EXISTS ix_transaccion_prestamo_origen_prestamo ON transaccion_prestamo_origen(prestamo_id);

INSERT INTO transaccion_prestamo_origen (transaccion_id, prestamo_id)
SELECT id, prestamo_origen_id FROM transaccion WHERE prestamo_origen_id IS NOT NULL
ON CONFLICT DO NOTHING;
COMMIT;
