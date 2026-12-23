package com.solesonic.service.chat.attachment;

import org.apache.commons.lang3.StringUtils;
import org.apache.tika.Tika;
import org.apache.tika.mime.MediaType;
import org.apache.tika.mime.MediaTypeRegistry;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Set;

/**
 * Whether a stored file is what its content type says. The upload trusts the type the client sends, which is enough
 * to read a file but not to pass it on to another system.
 * <p>
 * It looks at the content's signature only: a truncated PDF, a damaged image with a valid header, or one Office
 * format called another, passes.
 */
@Component
public class AttachmentContentCheck {

    /** What Tika reports when it recognises only the wrapper of an Office or OpenDocument file. */
    private static final Set<String> CONTAINERS = Set.of("application/zip", "application/x-tika-msoffice", "application/x-tika-ooxml");

    /** Text too, by Tika's account, but with a signature of its own that must be there. */
    private static final String RTF = "application/rtf";
    private static final String PDF = "application/pdf";

    private final Tika tika = new Tika();
    private final MediaTypeRegistry registry = MediaTypeRegistry.getDefaultRegistry();

    /**
     * @return why the file can't be passed on, as a sentence for the user that names it; empty when it can
     */
    public Optional<String> problem(String fileName, String contentType, byte[] content) {
        String name = StringUtils.defaultIfBlank(fileName, "The file");

        if (content == null || content.length == 0) {
            return Optional.of(name + " is empty");
        }

        MediaType stored = registry.normalize(MediaType.parse(contentType));
        //Without the file name, which is the client's too and would decide the answer.
        MediaType detected = registry.normalize(MediaType.parse(detect(content)));

        boolean matches = isText(stored) && !RTF.equals(stored.toString())
                ? isTextContent(detected, content)
                : isFormat(stored, detected);

        return matches ? Optional.empty() : Optional.of("%s isn't a valid %s file, or is damaged".formatted(name, contentType));
    }

    /** A detector can throw on text that opens like its format ("OggS ..."); such content is simply not recognised. */
    private String detect(byte[] content) {
        try {
            return tika.detect(content);
        } catch (RuntimeException unrecognised) {
            return MediaType.OCTET_STREAM.toString();
        }
    }

    /**
     * Any text will do: a CSV, log or Markdown file has no signature and is detected as plain text, or as whatever
     * its first characters resemble (a certificate, or a CSV whose first column is "ID3"). Tika can't name text in an
     * older single-byte encoding at all. So anything without NUL bytes counts as text, except a PDF, which can have none.
     */
    private boolean isTextContent(MediaType detected, byte[] content) {
        if (isText(detected)) {
            return true;
        }

        if (PDF.equals(detected.toString())) {
            return false;
        }

        for (byte value : content) {
            if (value == 0) {
                return false;
            }
        }

        return true;
    }

    private boolean isFormat(MediaType stored, MediaType detected) {
        return stored.equals(detected)
                || registry.isSpecializationOf(detected, stored)
                || CONTAINERS.contains(detected.toString()) && registry.isSpecializationOf(stored, detected);
    }

    private boolean isText(MediaType type) {
        return MediaType.TEXT_PLAIN.equals(type) || registry.isSpecializationOf(type, MediaType.TEXT_PLAIN);
    }
}
