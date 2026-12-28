package com.solesonic.api.speech;

import com.solesonic.model.speech.SpeechRequest;
import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.speech.SpeechService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Reads a text aloud for the signed-in user. The text is never logged. */
@RestController
@RequestMapping("/speech")
public class SpeechController {
    private static final MediaType MP3 = MediaType.parseMediaType("audio/mpeg");

    private final SpeechService speechService;
    private final UserRequestContext userRequestContext;

    public SpeechController(SpeechService speechService, UserRequestContext userRequestContext) {
        this.speechService = speechService;
        this.userRequestContext = userRequestContext;
    }

    @PostMapping
    public ResponseEntity<byte[]> speak(@RequestBody SpeechRequest speechRequest) {
        byte[] clip = speechService.speak(speechRequest.text(), userRequestContext.getUserId());

        return ResponseEntity.ok()
                .contentType(MP3)
                .cacheControl(CacheControl.noStore())
                .body(clip);
    }
}
