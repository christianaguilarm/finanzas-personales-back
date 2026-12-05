package cl.finanzas.personales.controller;

import cl.finanzas.personales.dto.ImportacionConfirmarRequest;
import cl.finanzas.personales.dto.ImportacionConfirmarResponse;
import cl.finanzas.personales.dto.ImportacionCupoResponse;
import cl.finanzas.personales.dto.ImportacionEstadoResponse;
import cl.finanzas.personales.service.UsuarioActualService;
import cl.finanzas.personales.service.importacion.ImportacionService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;
import java.util.UUID;

/** Importación de movimientos desde un archivo analizado con IA. El usuario sale del token. */
@RestController
@RequestMapping("/importaciones")
@RequiredArgsConstructor
public class ImportacionController {
    private final ImportacionService importacionService;
    private final UsuarioActualService usuarioActualService;

    @PostMapping(value = "/analisis", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, UUID>> analizar(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam("archivo") MultipartFile archivo
    ) {
        UUID jobId = importacionService.iniciarAnalisis(usuarioActualService.idActual(jwt), archivo);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(Map.of("jobId", jobId));
    }

    /** Análisis de archivos que le quedan al usuario esta semana. */
    @GetMapping("/cupo")
    public ImportacionCupoResponse cupo(@AuthenticationPrincipal Jwt jwt) {
        return importacionService.cupo(usuarioActualService.idActual(jwt));
    }

    @GetMapping("/analisis/{jobId}")
    public ImportacionEstadoResponse estado(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID jobId) {
        return importacionService.estado(jobId, usuarioActualService.idActual(jwt));
    }

    /** Cancela el análisis y lo descarta. Idempotente: siempre responde 204. */
    @DeleteMapping("/analisis/{jobId}")
    public ResponseEntity<Void> cancelar(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID jobId) {
        importacionService.cancelar(jobId, usuarioActualService.idActual(jwt));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/confirmar")
    public ImportacionConfirmarResponse confirmar(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody ImportacionConfirmarRequest request
    ) {
        return importacionService.confirmar(usuarioActualService.idActual(jwt), request.transacciones());
    }
}
