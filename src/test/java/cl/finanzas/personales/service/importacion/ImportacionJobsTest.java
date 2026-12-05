package cl.finanzas.personales.service.importacion;

import cl.finanzas.personales.dto.ImportacionAnalisisResponse;
import cl.finanzas.personales.dto.ImportacionEstadoResponse.Estado;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;


class ImportacionJobsTest {
    private final ImportacionJobs jobs = new ImportacionJobs(Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), ZoneOffset.UTC));

    @Test
    void entregaElResultadoSoloAlDueno() throws Exception {
        var resultado = new ImportacionAnalisisResponse("a.pdf", null, null, null, null, "", null, java.util.List.of());
        var id = jobs.iniciar(7L, () -> resultado);

        esperar(() -> jobs.estado(id, 7L).orElseThrow().estado() == Estado.LISTO);
        assertThat(jobs.estado(id, 7L).orElseThrow().resultado()).isSameAs(resultado);
        assertThat(jobs.estado(id, 8L)).isEmpty();
    }

    @Test
    void errorDeNegocioQuedaComoMensaje() throws Exception {
        var id = jobs.iniciar(7L, () -> {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "La IA no respondió");
        });
        esperar(() -> jobs.estado(id, 7L).orElseThrow().estado() == Estado.ERROR);
        assertThat(jobs.estado(id, 7L).orElseThrow().error()).isEqualTo("La IA no respondió");
    }

    @Test
    void limitaAnalisisSimultaneosPorUsuario() throws Exception {
        var liberar = new CountDownLatch(1);
        for (int i = 0; i < ImportacionJobs.MAX_PENDIENTES_POR_USUARIO; i++) {
            jobs.iniciar(7L, () -> {
                try {
                    liberar.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return null;
            });
        }
        assertThatThrownBy(() -> jobs.iniciar(7L, () -> null))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
        liberar.countDown();
    }

    @Test
    void cancelarInterrumpeElAnalisisYLiberaElCupo() throws Exception {
        var empezo = new CountDownLatch(1);
        var interrumpido = new CountDownLatch(1);
        var id = jobs.iniciar(7L, () -> {
            empezo.countDown();
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                interrumpido.countDown();
            }
            return null;
        });
        empezo.await(5, TimeUnit.SECONDS);

        jobs.cancelar(id, 8L); // otro usuario no puede cancelarlo
        assertThat(jobs.estado(id, 7L)).isPresent();

        jobs.cancelar(id, 7L);
        assertThat(interrumpido.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(jobs.estado(id, 7L)).isEmpty();
        jobs.cancelar(id, 7L); // idempotente
        for (int i = 0; i < ImportacionJobs.MAX_PENDIENTES_POR_USUARIO; i++) {
            jobs.iniciar(7L, () -> null);
        }
    }

    @Test
    void avisaElFalloSoloSiNoSeCancelo() throws Exception {
        var fallos = new java.util.concurrent.atomic.AtomicInteger();
        var id = jobs.iniciar(7L, () -> {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "No se pudo leer");
        }, fallos::incrementAndGet);
        esperar(() -> jobs.estado(id, 7L).orElseThrow().estado() == Estado.ERROR);
        esperar(() -> fallos.get() == 1);

        var empezo = new CountDownLatch(1);
        var cancelado = jobs.iniciar(7L, () -> {
            empezo.countDown();
            try {
                Thread.sleep(10_000);
            } catch (InterruptedException e) {
                throw new IllegalStateException("interrumpido");
            }
            return null;
        }, fallos::incrementAndGet);
        empezo.await(5, TimeUnit.SECONDS);
        jobs.cancelar(cancelado, 7L);
        Thread.sleep(200);
        assertThat(fallos.get()).isEqualTo(1);
    }

    private static void esperar(java.util.function.BooleanSupplier condicion) throws InterruptedException {
        long limite = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condicion.getAsBoolean()) {
            if (System.nanoTime() > limite) throw new AssertionError("El análisis no terminó a tiempo");
            Thread.sleep(10);
        }
    }
}
