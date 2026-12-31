package com.solesonic.config.google;

public class GoogleConstants {
    public static final String GOOGLE_AUTH_WEB_CLIENT = "googleAuthWebClient";
    public static final String GOOGLE_API_WEB_CLIENT = "googleApiWebClient";

    /** Adds no token itself: {@code GmailReader} names the user on each call. */
    public static final String GMAIL_READER_WEB_CLIENT = "gmailReaderWebClient";

    /** Has no base address and adds no token: {@code GoogleUserApi} gives both. */
    public static final String GOOGLE_USER_API_WEB_CLIENT = "googleUserApiWebClient";

    private GoogleConstants() {
    }
}
