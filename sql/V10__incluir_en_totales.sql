-- Ejecutar antes de desplegar el backend: producción usa ddl-auto=validate.
-- Permite dejar una transacción fuera de los ingresos y egresos del mes (por ejemplo un préstamo
-- que se devuelve a los pocos días). Sigue moviendo el saldo de la cuenta.
ALTER TABLE transaccion ADD COLUMN IF NOT EXISTS incluir_en_totales boolean NOT NULL DEFAULT true;
