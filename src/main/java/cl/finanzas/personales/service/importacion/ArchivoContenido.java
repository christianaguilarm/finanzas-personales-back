package cl.finanzas.personales.service.importacion;

/**
 * Archivo ya leído y listo para enviarlo a la IA. Se lee dentro del request porque el
 * MultipartFile deja de existir cuando el análisis sigue en segundo plano.
 *
 * @param formato PDF e IMAGEN llevan {@code datos} en base64; TEXTO lleva el contenido plano.
 */
public record ArchivoContenido(Formato formato, String nombre, String mediaType, String datos) {
    public enum Formato { PDF, IMAGEN, TEXTO }
}
