package cl.finanzas.personales.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/** Un análisis de archivo con IA ya iniciado; se cuentan para el límite semanal por usuario. */
@Entity
@Getter
@Setter
public class ImportacionAnalisis {
    @Id
    private UUID id;
    @Column(nullable = false)
    private Long userId;
    @Column(nullable = false, length = 255)
    private String archivo;
    @Column(nullable = false)
    private Instant creadoEn;
}
