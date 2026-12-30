package com.solesonic.service.chat.attachment;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class AttachmentContentCheckTest {

    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13};
    private static final byte[] PDF = "%PDF-1.7\n1 0 obj".getBytes(StandardCharsets.UTF_8);
    private static final byte[] TEXT = "2026-12-23 01:00:00 INFO started, ok\n".getBytes(StandardCharsets.UTF_8);

    private static final AttachmentContentCheck check = new AttachmentContentCheck();

    @Test
    void anEmptyFileIsRefusedByName() {
        assertThat(check.problem("photo.png", "image/png", new byte[0])).hasValue("photo.png is empty");
        assertThat(check.problem("photo.png", "image/png", null)).hasValue("photo.png is empty");
    }

    @Test
    void contentThatIsWhatItSaysPasses() {
        assertThat(check.problem("a.png", "image/png", PNG)).isEmpty();
        assertThat(check.problem("a.pdf", "application/pdf", PDF)).isEmpty();
        assertThat(check.problem("a.rtf", "application/rtf", "{\\rtf1\\ansi hi}".getBytes(StandardCharsets.UTF_8))).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"text/plain", "text/csv", "text/markdown", "application/json", "text/xml", "application/xml", "text/html"})
    void aTextTypeTakesAnyText(String contentType) {
        assertThat(check.problem("a", contentType, TEXT)).isEmpty();
        assertThat(check.problem("a", contentType, "From: a@b.c\nSubject: x\n\nhi".getBytes(StandardCharsets.UTF_8))).isEmpty();
    }

    /** Tika can't name either, and both are ordinary exports (Excel's CSV, PowerShell's logs). */
    @Test
    void textInAnOlderEncodingPasses() {
        assertThat(check.problem("a.csv", "text/csv", "résumé;café\n".getBytes(StandardCharsets.ISO_8859_1))).isEmpty();
        assertThat(check.problem("a.log", "text/plain", "started\n".getBytes(StandardCharsets.UTF_16))).isEmpty();
    }

    /** Tika names each of these by its first characters, or fails on them. */
    @ParameterizedTest
    @ValueSource(strings = {"-----BEGIN CERTIFICATE-----\nMIIB\n", "ID3,name\n1,a\n", "MZ,name\n1,a\n", "OggS test log line, long enough\n"})
    void textThatOpensLikeABinaryFormatPasses(String text) {
        assertThat(check.problem("a.txt", "text/plain", text.getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(check.problem("a.png", "image/png", text.getBytes(StandardCharsets.UTF_8))).isPresent();
    }

    @ParameterizedTest
    @CsvSource({"image/png", "image/jpeg", "application/pdf", "application/rtf", "application/msword"})
    void textCalledSomethingElseIsRefused(String contentType) {
        assertThat(check.problem("a.bin", contentType, TEXT)).hasValueSatisfying(problem ->
                assertThat(problem).contains("a.bin").contains(contentType));
    }

    @Test
    void aKnownBinaryFormatCalledTextIsRefused() {
        assertThat(check.problem("a.txt", "text/plain", PDF)).isPresent();
        assertThat(check.problem("a.csv", "text/csv", PNG)).isPresent();
        assertThat(check.problem("a.txt", "text/plain", new byte[]{0, 1, 2, 3, (byte) 200, 0, 7, 9})).isPresent();
    }

    @Test
    void oneImageFormatCalledAnotherIsRefused() {
        assertThat(check.problem("a.jpg", "image/jpeg", PNG)).isPresent();
    }
}
