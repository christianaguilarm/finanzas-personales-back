package cl.finanzas.personales.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Movimientos revisados por el usuario que se guardan juntos: todos o ninguno. */
public record ImportacionConfirmarRequest(
        @NotEmpty(message = "Selecciona al menos un movimiento")
        @Size(max = 500, message = "Se pueden importar hasta 500 movimientos a la vez")
        List<@NotNull @Valid TransaccionRequest> transacciones
) {
}
