package cl.finanzas.personales.service.importacion;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ArchivoContenidoExtractorTest {
    private final ArchivoContenidoExtractor extractor = new ArchivoContenidoExtractor();

    @Test
    void pdfSeEnviaEnBase64AunqueLaExtensionMienta() {
        var contenido = extractor.extraer("cartola.txt", "%PDF-1.7 contenido".getBytes(StandardCharsets.US_ASCII));
        assertThat(contenido.formato()).isEqualTo(ArchivoContenido.Formato.PDF);
        assertThat(contenido.mediaType()).isEqualTo("application/pdf");
        assertThat(contenido.datos()).isEqualTo("JVBERi0xLjcgY29udGVuaWRv");
    }

    @Test
    void imagenSeDetectaPorSusBytes() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0};
        var contenido = extractor.extraer("captura", png);
        assertThat(contenido.formato()).isEqualTo(ArchivoContenido.Formato.IMAGEN);
        assertThat(contenido.mediaType()).isEqualTo("image/png");
    }

    @Test
    void excelSeConvierteATextoPorHojaConValoresFormateados() throws Exception {
        byte[] xlsx;
        try (var libro = new XSSFWorkbook(); var salida = new ByteArrayOutputStream()) {
            var hoja = libro.createSheet("Movimientos");
            var encabezado = hoja.createRow(0);
            encabezado.createCell(0).setCellValue("Fecha");
            encabezado.createCell(1).setCellValue("Detalle");
            encabezado.createCell(2).setCellValue("Cargo");
            var fila = hoja.createRow(1);
            fila.createCell(0).setCellValue("05-11-2026");
            fila.createCell(1).setCellValue("Supermercado; Lider");
            fila.createCell(2).setCellValue(12990);
            hoja.createRow(2); // fila vacía, se omite
            libro.write(salida);
            xlsx = salida.toByteArray();
        }

        var contenido = extractor.extraer("cartola.xlsx", xlsx);

        assertThat(contenido.formato()).isEqualTo(ArchivoContenido.Formato.TEXTO);
        assertThat(contenido.datos()).isEqualTo("""
                ### Hoja: Movimientos
                Fecha;Detalle;Cargo
                05-11-2026;"Supermercado; Lider";12990
                """);
    }

    @Test
    void csvEnWindows1252SeDecodificaSinPerderTildes() {
        byte[] bytes = "Fecha;Descripción\n01-11-2026;Farmacia Ñuñoa\n".getBytes(Charset.forName("windows-1252"));
        var contenido = extractor.extraer("movimientos.csv", bytes);
        assertThat(contenido.formato()).isEqualTo(ArchivoContenido.Formato.TEXTO);
        assertThat(contenido.datos()).contains("Descripción").contains("Ñuñoa");
    }

    @Test
    void formatoDesconocidoEs415() {
        assertThatThrownBy(() -> extractor.extraer("documento.docx", new byte[]{'P', 'K', 3, 4, 0}))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
    }

    @Test
    void excelCorruptoEs400() {
        assertThatThrownBy(() -> extractor.extraer("cartola.xlsx", new byte[]{'P', 'K', 3, 4, 1, 2, 3, 4}))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
