package cl.finanzas.personales.service.importacion;

import cl.finanzas.personales.dto.ImportacionAnalisisResponse;
import cl.finanzas.personales.dto.ImportacionEstadoResponse;
import cl.finanzas.personales.dto.ImportacionEstadoResponse.Estado;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Análisis en segundo plano, en memoria. El router de Heroku corta los requests a los 30 s y un
 * PDF largo puede tardar más, así que el POST responde al tiro y la UI consulta el estado.
 * Los resultados expiran a los 30 minutos; si el dyno se reinicia, el usuario vuelve a subir el archivo.
 */
@Slf4j
@Component
public class ImportacionJobs {
    static final Duration VIGENCIA = Duration.ofMinutes(30);
    static final int MAX_PENDIENTES_POR_USUARIO = 2;

    private final Clock clock;
    private final Map<UUID, Job> jobs = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor ejecutor = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(20), r -> {
                Thread hilo = new Thread(r, "importacion-ia");
                hilo.setDaemon(true);
                return hilo;
            });

    public ImportacionJobs(Clock clock) {
        this.clock = clock;
    }

    public UUID iniciar(Long userId, Supplier<ImportacionAnalisisResponse> analisis) {
        return iniciar(userId, analisis, () -> { });
    }

    /** @param alFallar se ejecuta si el análisis termina con error (no si se cancela). */
    public UUID iniciar(Long userId, Supplier<ImportacionAnalisisResponse> analisis, Runnable alFallar) {
        long pendientes = jobs.values().stream()
                .filter(j -> j.userId.equals(userId) && j.estado == Estado.PENDIENTE).count();
        if (pendientes >= MAX_PENDIENTES_POR_USUARIO) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Ya hay archivos analizándose. Espera a que terminen");
        }
        UUID id = UUID.randomUUID();
        Job job = new Job(userId, clock.instant().plus(VIGENCIA));
        jobs.put(id, job);
        try {
            job.tarea = ejecutor.submit(() -> ejecutar(job, analisis, alFallar));
        } catch (RejectedExecutionException e) {
            jobs.remove(id);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Hay muchos análisis en curso. Inténtalo en unos minutos");
        }
        return id;
    }

    /** Solo el dueño ve su análisis; para cualquier otro usuario no existe. */
    public Optional<ImportacionEstadoResponse> estado(UUID id, Long userId) {
        Job job = jobs.get(id);
        if (job == null || !job.userId.equals(userId) || !clock.instant().isBefore(job.expiraEn)) {
            return Optional.empty();
        }
        return Optional.of(new ImportacionEstadoResponse(id, job.estado, job.resultado, job.error));
    }

    /**
     * Descarta el análisis y corta la llamada a la IA si sigue en curso. Es idempotente: un
     * análisis inexistente, vencido o de otro usuario no hace nada.
     */
    public void cancelar(UUID id, Long userId) {
        Job job = jobs.get(id);
        if (job == null || !job.userId.equals(userId)) return;
        jobs.remove(id);
        job.cancelado = true;
        if (job.tarea != null) job.tarea.cancel(true);
    }

    private void ejecutar(Job job, Supplier<ImportacionAnalisisResponse> analisis, Runnable alFallar) {
        if (job.cancelado) return;
        try {
            job.resultado = analisis.get();
            job.estado = Estado.LISTO;
        } catch (ResponseStatusException e) {
            job.error = e.getReason();
            job.estado = Estado.ERROR;
            if (!job.cancelado) avisarFallo(alFallar);
        } catch (RuntimeException e) {
            if (job.cancelado) return;
            log.error("Fallo inesperado analizando un archivo de importación", e);
            job.error = "No se pudo analizar el archivo. Inténtalo nuevamente";
            job.estado = Estado.ERROR;
            avisarFallo(alFallar);
        }
    }

    private static void avisarFallo(Runnable alFallar) {
        try {
            alFallar.run();
        } catch (RuntimeException e) {
            log.warn("No se pudo devolver el cupo de un análisis fallido", e);
        }
    }

    @Scheduled(fixedDelay = 5, timeUnit = TimeUnit.MINUTES)
    public void limpiarVencidos() {
        Instant ahora = clock.instant();
        jobs.values().removeIf(j -> !ahora.isBefore(j.expiraEn));
    }

    @PreDestroy
    void cerrar() {
        ejecutor.shutdownNow();
    }

    private static final class Job {
        final Long userId;
        final Instant expiraEn;
        volatile Estado estado = Estado.PENDIENTE;
        volatile ImportacionAnalisisResponse resultado;
        volatile String error;
        volatile boolean cancelado;
        volatile Future<?> tarea;

        Job(Long userId, Instant expiraEn) {
            this.userId = userId;
            this.expiraEn = expiraEn;
        }
    }
}
