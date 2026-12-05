package cl.finanzas.personales.controller;

import cl.finanzas.personales.configuration.SecurityConfiguration;
import cl.finanzas.personales.configuration.TimeConfiguration;
import cl.finanzas.personales.dto.ImportacionConfirmarResponse;
import cl.finanzas.personales.dto.ImportacionCupoResponse;
import cl.finanzas.personales.service.UsuarioActualService;
import cl.finanzas.personales.service.importacion.ImportacionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ImportacionController.class)
@Import({SecurityConfiguration.class, TimeConfiguration.class})
@TestPropertySource(properties = {
        "spring.security.oauth2.resourceserver.jwt.issuer-uri=https://tenant.example.com/",
        "app.auth0.audiences=https://finanzas.example.com"
})
class ImportacionControllerTest {
    @Autowired MockMvc mvc;
    @MockitoBean ImportacionService importacion;
    @MockitoBean UsuarioActualService usuario;
    @MockitoBean JwtDecoder decoder;

    private final MockMultipartFile archivo =
            new MockMultipartFile("archivo", "cartola.pdf", "application/pdf", "%PDF-1.7".getBytes());

    @Test
    void cupoEsDelUsuarioDelToken() throws Exception {
        when(usuario.idActual(any())).thenReturn(7L);
        when(importacion.cupo(7L)).thenReturn(new ImportacionCupoResponse(5, 2, 3, LocalDate.of(2026, 12, 7)));
        mvc.perform(get("/importaciones/cupo")).andExpect(status().isUnauthorized());
        mvc.perform(get("/importaciones/cupo").with(jwt()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.restantes").value(3))
                .andExpect(jsonPath("$.renuevaEl").value("2026-12-07"));
    }

    @Test
    void requiereToken() throws Exception {
        mvc.perform(multipart("/importaciones/analisis").file(archivo)).andExpect(status().isUnauthorized());
        verifyNoInteractions(importacion);
    }

    @Test
    void analisisResponde202ConElJobDelUsuarioDelToken() throws Exception {
        UUID jobId = UUID.randomUUID();
        when(usuario.idActual(any())).thenReturn(7L);
        when(importacion.iniciarAnalisis(eq(7L), any())).thenReturn(jobId);

        mvc.perform(multipart("/importaciones/analisis").file(archivo).with(jwt()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").value(jobId.toString()));
    }

    @Test
    void cancelarUsaElUsuarioDelTokenYResponde204() throws Exception {
        UUID jobId = UUID.randomUUID();
        when(usuario.idActual(any())).thenReturn(7L);
        mvc.perform(delete("/importaciones/analisis/" + jobId)).andExpect(status().isUnauthorized());
        mvc.perform(delete("/importaciones/analisis/" + jobId).with(jwt())).andExpect(status().isNoContent());
        verify(importacion).cancelar(jobId, 7L);
    }

    @Test
    void confirmarValidaCadaMovimientoAntesDeGuardar() throws Exception {
        when(usuario.idActual(any())).thenReturn(7L);
        mvc.perform(post("/importaciones/confirmar").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transacciones\":[]}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/importaciones/confirmar").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transacciones\":[{\"fecha\":\"2026-11-02\",\"monto\":1000,\"medio\":\"CREDITO\"}]}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(importacion);

        when(importacion.confirmar(eq(7L), anyList())).thenReturn(new ImportacionConfirmarResponse(1, List.of(5L)));
        mvc.perform(post("/importaciones/confirmar").with(jwt()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"transacciones\":[{\"cuentaId\":10,\"tipo\":\"EGRESO\",\"fecha\":\"2026-11-02\","
                                + "\"monto\":1000,\"medio\":\"CREDITO\"}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.creadas").value(1));
        verify(importacion).confirmar(eq(7L), anyList());
    }
}
