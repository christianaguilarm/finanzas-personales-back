package cl.finanzas.personales.repository;

import cl.finanzas.personales.model.ImportacionAnalisis;
import org.h2.jdbcx.JdbcDataSource;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ImportacionAnalisisSchemaTest {
    @Test
    void scriptCreaEsquemaCompatibleConValidateYConservaDatosAlRepetirse() throws Exception {
        var dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        var script = new ResourceDatabasePopulator(new FileSystemResource("sql/V11__importacion_analisis.sql"));
        script.execute(dataSource);
        UUID id = UUID.randomUUID();
        try (var connection = dataSource.getConnection();
             var insert = connection.prepareStatement("""
                     INSERT INTO importacion_analisis (id, user_id, archivo, creado_en)
                     VALUES (?, 7, 'cartola.pdf', CURRENT_TIMESTAMP)
                     """)) {
            insert.setObject(1, id);
            insert.executeUpdate();
        }
        script.execute(dataSource);
        var registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.connection.datasource", dataSource)
                .applySetting("hibernate.hbm2ddl.auto", "validate")
                .build();
        try {
            var metadata = new MetadataSources(registry).addAnnotatedClass(ImportacionAnalisis.class)
                    .getMetadataBuilder().applyPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                    .build();
            try (var sessionFactory = metadata.buildSessionFactory();
                 var session = sessionFactory.openSession()) {
                var analisis = session.find(ImportacionAnalisis.class, id);
                assertEquals(7L, analisis.getUserId());
                assertEquals("cartola.pdf", analisis.getArchivo());
                assertNotNull(analisis.getCreadoEn());
            }
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
        }
    }
}
