package cl.finanzas.personales.repository;

import cl.finanzas.personales.model.ImportacionAnalisis;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.UUID;

public interface ImportacionAnalisisRepository extends JpaRepository<ImportacionAnalisis, UUID> {
    long countByUserIdAndCreadoEnGreaterThanEqual(Long userId, Instant desde);
}
