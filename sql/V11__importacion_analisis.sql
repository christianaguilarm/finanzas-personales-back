-- Ejecutar antes de arrancar la version que limita los analisis de importacion por semana.
-- Produccion usa ddl-auto=validate: Hibernate NO crea esta tabla.
-- Es un script manual; el proyecto no tiene Flyway/Liquibase.
-- Puede ejecutarse nuevamente sin borrar registros ni modificar tablas existentes.

CREATE TABLE IF NOT EXISTS importacion_analisis (
    id UUID NOT NULL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    archivo VARCHAR(255) NOT NULL,
    creado_en TIMESTAMP(6) WITH TIME ZONE NOT NULL
);

CREATE INDEX IF NOT EXISTS ix_importacion_analisis_user_creado
    ON importacion_analisis (user_id, creado_en);
