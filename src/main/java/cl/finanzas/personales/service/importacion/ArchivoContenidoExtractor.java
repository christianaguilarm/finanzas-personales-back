package cl.finanzas.personales.service.importacion;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/** Convierte el archivo subido en contenido que Claude puede leer, según su tipo real. */
@Component
public class ArchivoContenidoExtractor {
    /** Tope de texto enviado desde planillas y CSV. */
    static final int MAX_CARACTERES_TEXTO = 400_000;

    public ArchivoContenido extraer(MultipartFile archivo) {
        if (archivo == null || archivo.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Selecciona un archivo con contenido");
        }
        String nombre = archivo.getOriginalFilename() == null ? "archivo" : archivo.getOriginalFilename();
        try {
            return extraer(nombre, archivo.getBytes());
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No se pudo leer el archivo");
        }
    }

    ArchivoContenido extraer(String nombre, byte[] bytes) {
        String extension = extension(nombre);
        // Primero los bytes: el nombre y el content-type los controla el cliente.
        if (empiezaCon(bytes, "%PDF")) {
            return new ArchivoContenido(ArchivoContenido.Formato.PDF, nombre, "application/pdf", base64(bytes));
        }
        String imagen = tipoImagen(bytes);
        if (imagen != null) {
            return new ArchivoContenido(ArchivoContenido.Formato.IMAGEN, nombre, imagen, base64(bytes));
        }
        boolean zip = bytes.length > 3 && bytes[0] == 'P' && bytes[1] == 'K';
        boolean ole = bytes.length > 7 && (bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF
                && (bytes[2] & 0xFF) == 0x11 && (bytes[3] & 0xFF) == 0xE0;
        if ((zip && extension.equals("xlsx")) || (ole && extension.equals("xls"))) {
            return new ArchivoContenido(ArchivoContenido.Formato.TEXTO, nombre, "text/csv", planillaATexto(bytes));
        }
        if (!zip && !ole && (extension.equals("csv") || extension.equals("txt") || extension.equals("tsv"))) {
            return new ArchivoContenido(ArchivoContenido.Formato.TEXTO, nombre, "text/plain",
                    limitar(decodificarTexto(bytes)));
        }
        throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "Formato no soportado. Sube un PDF, Excel (.xlsx/.xls), CSV o una imagen PNG/JPG/WEBP");
    }

    /** Cada hoja como CSV (separado por ;) con el texto tal como se ve en Excel. */
    String planillaATexto(byte[] bytes) {
        try (Workbook libro = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            DataFormatter formato = new DataFormatter(Locale.forLanguageTag("es-CL"));
            FormulaEvaluator evaluador = libro.getCreationHelper().createFormulaEvaluator();
            StringBuilder texto = new StringBuilder();
            for (Sheet hoja : libro) {
                texto.append("### Hoja: ").append(hoja.getSheetName()).append('\n');
                for (Row fila : hoja) {
                    StringBuilder linea = new StringBuilder();
                    boolean conDatos = false;
                    for (int i = 0; i < Math.max(fila.getLastCellNum(), 0); i++) {
                        Cell celda = fila.getCell(i);
                        String valor = celda == null ? "" : formato.formatCellValue(celda, evaluador).trim();
                        if (!valor.isEmpty()) conDatos = true;
                        if (i > 0) linea.append(';');
                        linea.append(csv(valor));
                    }
                    if (conDatos) texto.append(linea).append('\n');
                    limitar(texto);
                }
            }
            return texto.toString();
        } catch (IOException | RuntimeException e) {
            if (e instanceof ResponseStatusException rse) throw rse;
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No se pudo leer la planilla Excel");
        }
    }

    private static String csv(String valor) {
        if (valor.contains(";") || valor.contains("\"") || valor.contains("\n")) {
            return '"' + valor.replace("\"", "\"\"") + '"';
        }
        return valor;
    }

    private static String limitar(CharSequence texto) {
        if (texto.length() <= MAX_CARACTERES_TEXTO) return texto.toString();
        throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                "El archivo tiene demasiado contenido. Divídelo en partes más pequeñas");
    }

    /** UTF-8 si es válido; si no, Windows-1252, que es como exportan muchos bancos. */
    private static String decodificarTexto(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString().replace("﻿", "");
        } catch (CharacterCodingException e) {
            return new String(bytes, Charset.forName("windows-1252"));
        }
    }

    private static String tipoImagen(byte[] b) {
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "image/jpeg";
        if (b.length > 12 && empiezaCon(b, "RIFF") && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') {
            return "image/webp";
        }
        return null;
    }

    private static boolean empiezaCon(byte[] bytes, String prefijo) {
        if (bytes.length < prefijo.length()) return false;
        for (int i = 0; i < prefijo.length(); i++) {
            if (bytes[i] != prefijo.charAt(i)) return false;
        }
        return true;
    }

    private static String extension(String nombre) {
        int punto = nombre.lastIndexOf('.');
        return punto < 0 ? "" : nombre.substring(punto + 1).toLowerCase(Locale.ROOT);
    }

    private static String base64(byte[] bytes) {
        return Base64.getEncoder().encodeToString(bytes);
    }
}
