package cl.finanzas.personales.dto;

import java.util.List;

public record ImportacionConfirmarResponse(int creadas, List<Long> ids) {
}
