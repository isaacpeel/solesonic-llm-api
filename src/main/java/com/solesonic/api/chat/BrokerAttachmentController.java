package com.solesonic.api.chat;

import com.solesonic.model.chat.attachment.ChatAttachment;
import com.solesonic.service.chat.attachment.AttachmentContentCheck;
import com.solesonic.service.chat.attachment.ChatAttachmentService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

/**
 * Hands a user's own chat attachment to the MCP server, which sends it on to Jira as that user.
 * <p>
 * Separate from {@code GET /attachments/{id}}, which also serves files other people put in a shared chat and doesn't
 * check content. This one takes only the user's token as the MCP server's broker client exchanged it, and only
 * serves files its {@code sub} uploaded.
 */
@RestController
@RequestMapping(BrokerAttachmentController.PATH)
public class BrokerAttachmentController {
    private static final Logger log = LoggerFactory.getLogger(BrokerAttachmentController.class);

    public static final String PATH = "/broker/attachments";
    private static final String UNNAMED = "attachment";

    private final ChatAttachmentService chatAttachmentService;
    private final AttachmentContentCheck attachmentContentCheck;

    public BrokerAttachmentController(ChatAttachmentService chatAttachmentService,
                                      AttachmentContentCheck attachmentContentCheck) {
        this.chatAttachmentService = chatAttachmentService;
        this.attachmentContentCheck = attachmentContentCheck;
    }

    @GetMapping("/{attachmentId}")
    @PreAuthorize("@brokerAccess.mayReadFiles(authentication)")
    public ResponseEntity<byte[]> download(@PathVariable UUID attachmentId, JwtAuthenticationToken authentication) {
        UUID userId = UUID.fromString(authentication.getToken().getSubject());

        log.info("Attachment {} requested through the broker for user {}", attachmentId, userId);

        ChatAttachment attachment = chatAttachmentService.getOwned(attachmentId, userId);

        attachmentContentCheck.problem(attachment.getFileName(), attachment.getContentType(), attachment.getFileData())
                .ifPresent(problem -> {
                    throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, problem);
                });

        //Always named: the MCP server takes an answer without a file name for something other than a file.
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(Objects.requireNonNullElse(attachment.getFileName(), UNNAMED), StandardCharsets.UTF_8)
                .build();

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(attachment.getContentType()))
                .contentLength(attachment.getFileData().length)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(attachment.getFileData());
    }
}
