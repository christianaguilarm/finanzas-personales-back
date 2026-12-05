package cl.finanzas.personales.service.importacion;

import cl.finanzas.personales.configuration.ImportacionProperties;
import cl.finanzas.personales.dto.ImportacionCupoResponse;
import cl.finanzas.personales.model.ImportacionAnalisis;
import cl.finanzas.personales.repository.AppUserRepository;
import cl.finanzas.personales.repository.ImportacionAnalisisRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.UUID;

/**
 * Límite de análisis de archivos por usuario y semana (lunes a domingo, hora de Chile). Cada
 * análisis consume tokens de Claude: se cuenta al iniciarlo, también si después se cancela, y se
 * devuelve solo si falla.
 */
@Service
@RequiredArgsConstructor
public class ImportacionCupoService {
    static final ZoneId ZONA = ZoneId.of("America/Santiago");
    private static final DateTimeFormatter FORMATO = DateTimeFormatter.ofPattern("dd-MM-yyyy");

    private final ImportacionAnalisisRepository repository;
    private final AppUserRepository appUserRepository;
    private final ImportacionProperties properties;
    private final Clock clock;

    @Transactional(readOnly = true)
    public ImportacionCupoResponse consultar(Long userId) {
        int usados = (int) repository.countByUserIdAndCreadoEnGreaterThanEqual(userId, inicioSemana());
        int limite = properties.getLimiteSemanal();
        return new ImportacionCupoResponse(limite, usados, Math.max(limite - usados, 0), proximoLunes());
    }

    /** Reserva un análisis de la semana o responde 429. Bloquea al usuario para no exceder el límite en paralelo. */
    @Transactional
    public UUID reservar(Long userId, String archivo) {
        appUserRepository.bloquearPorId(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "El usuario no existe"));
        long usados = repository.countByUserIdAndCreadoEnGreaterThanEqual(userId, inicioSemana());
        int limite = properties.getLimiteSemanal();
        if (usados >= limite) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Alcanzaste el máximo de " + limite + " archivos analizados esta semana. "
                            + "Podrás analizar más desde el lunes " + proximoLunes().format(FORMATO));
        }
        var registro = new ImportacionAnalisis();
        registro.setId(UUID.randomUUID());
        registro.setUserId(userId);
        registro.setArchivo(archivo.length() > 255 ? archivo.substring(0, 255) : archivo);
        registro.setCreadoEn(clock.instant());
        repository.save(registro);
        return registro.getId();
    }

    /** Devuelve el análisis a la semana cuando no llegó a producir una propuesta. */
    @Transactional
    public void liberar(UUID reservaId) {
        repository.deleteById(reservaId);
    }

    Instant inicioSemana() {
        return hoy().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).atStartOfDay(ZONA).toInstant();
    }

    private LocalDate proximoLunes() {
        return hoy().with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    }

    private LocalDate hoy() {
        return LocalDate.ofInstant(clock.instant(), ZONA);
    }
}
