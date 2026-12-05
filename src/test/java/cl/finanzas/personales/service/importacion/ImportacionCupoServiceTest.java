package cl.finanzas.personales.service.importacion;

import cl.finanzas.personales.configuration.ImportacionProperties;
import cl.finanzas.personales.model.AppUser;
import cl.finanzas.personales.model.ImportacionAnalisis;
import cl.finanzas.personales.repository.AppUserRepository;
import cl.finanzas.personales.repository.ImportacionAnalisisRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ImportacionCupoServiceTest {
    private static final Long USER = 7L;
    // Lunes 7-12-2026 01:30 UTC = domingo 6-12 22:30 en Chile (UTC-3 en verano).
    private static final Instant DOMINGO_NOCHE_CHILE = Instant.parse("2026-12-07T01:30:00Z");
    // Lunes 30-11-2026 00:00 en Chile.
    private static final Instant LUNES_CHILE = Instant.parse("2026-11-30T03:00:00Z");

    @Mock ImportacionAnalisisRepository repository;
    @Mock AppUserRepository appUserRepository;

    private ImportacionCupoService servicio(Instant ahora, int limite) {
        var properties = new ImportacionProperties();
        properties.setLimiteSemanal(limite);
        return new ImportacionCupoService(repository, appUserRepository, properties, Clock.fixed(ahora, ZoneOffset.UTC));
    }

    @Test
    void laSemanaEsDeLunesADomingoEnHoraDeChile() {
        var cupo = servicio(DOMINGO_NOCHE_CHILE, 5);
        assertThat(cupo.inicioSemana()).isEqualTo(LUNES_CHILE);
        when(repository.countByUserIdAndCreadoEnGreaterThanEqual(USER, LUNES_CHILE)).thenReturn(2L);

        var respuesta = cupo.consultar(USER);
        assertThat(respuesta.limite()).isEqualTo(5);
        assertThat(respuesta.usados()).isEqualTo(2);
        assertThat(respuesta.restantes()).isEqualTo(3);
        assertThat(respuesta.renuevaEl()).isEqualTo(LocalDate.of(2026, 12, 7));
    }

    @Test
    void reservaRegistraElAnalisisMientrasQuedeCupo() {
        var cupo = servicio(DOMINGO_NOCHE_CHILE, 5);
        when(appUserRepository.bloquearPorId(USER)).thenReturn(Optional.of(new AppUser()));
        when(repository.countByUserIdAndCreadoEnGreaterThanEqual(USER, LUNES_CHILE)).thenReturn(4L);

        UUID id = cupo.reservar(USER, "cartola.pdf");

        var guardado = ArgumentCaptor.forClass(ImportacionAnalisis.class);
        verify(repository).save(guardado.capture());
        assertThat(guardado.getValue().getId()).isEqualTo(id);
        assertThat(guardado.getValue().getUserId()).isEqualTo(USER);
        assertThat(guardado.getValue().getArchivo()).isEqualTo("cartola.pdf");
        assertThat(guardado.getValue().getCreadoEn()).isEqualTo(DOMINGO_NOCHE_CHILE);
    }

    @Test
    void alLlegarAlLimiteResponde429ConLaFechaDeRenovacion() {
        var cupo = servicio(DOMINGO_NOCHE_CHILE, 5);
        when(appUserRepository.bloquearPorId(USER)).thenReturn(Optional.of(new AppUser()));
        when(repository.countByUserIdAndCreadoEnGreaterThanEqual(USER, LUNES_CHILE)).thenReturn(5L);

        assertThatThrownBy(() -> cupo.reservar(USER, "cartola.pdf"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
                    assertThat(e.getReason()).contains("5 archivos").contains("lunes 07-12-2026");
                });
        verify(repository, never()).save(any());
        assertThat(cupo.consultar(USER).restantes()).isZero();
    }

    @Test
    void liberarBorraLaReserva() {
        UUID id = UUID.randomUUID();
        servicio(LUNES_CHILE, 5).liberar(id);
        verify(repository).deleteById(id);
    }
}
