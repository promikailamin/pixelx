package pro.pixelx.preview;

import java.io.File;

/**
 * Structured error thrown when a layout XML file contains syntax or structure errors.
 */
final class PreviewException extends Exception {
    final File file;
    final int line;
    final int column;
    final String details;
    final String rawXml;

    PreviewException(File file, int line, int column, String details, String rawXml, Throwable cause) {
        super(details, cause);
        this.file = file;
        this.line = line;
        this.column = column;
        this.details = details != null && !details.isEmpty() ? details : "Invalid XML layout";
        this.rawXml = rawXml;
    }
}
