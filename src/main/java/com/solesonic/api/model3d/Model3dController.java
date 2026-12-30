package com.solesonic.api.model3d;

import com.solesonic.service.model3d.Model3dServiceClient;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * The way from the browser to solesonic-3d-generation, which has no public address. A request goes on with the user's own token, and the
 * service decides what they may see: their own models, and under {@code /admin} everyone's, for the {@code image-admin} role. Nothing here
 * reads the request or the answer.
 */
@RestController
public class Model3dController {
    private static final Logger log = LoggerFactory.getLogger(Model3dController.class);

    private static final List<String> ANSWER_HEADERS = List.of(HttpHeaders.CONTENT_TYPE, HttpHeaders.CONTENT_LENGTH,
            HttpHeaders.CONTENT_DISPOSITION, HttpHeaders.CACHE_CONTROL);

    private final Model3dServiceClient model3dServiceClient;

    public Model3dController(Model3dServiceClient model3dServiceClient) {
        this.model3dServiceClient = model3dServiceClient;
    }

    @RequestMapping(path = {"/3d-models", "/3d-models/**"},
            method = {RequestMethod.GET, RequestMethod.PATCH, RequestMethod.DELETE})
    public void passOn(HttpServletRequest request,
                       HttpServletResponse response,
                       @RequestHeader(name = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
                       @RequestBody(required = false) byte @Nullable [] body) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        String pathAndQuery = request.getQueryString() == null ? path : path + "?" + request.getQueryString();

        try {
            model3dServiceClient.passOn(HttpMethod.valueOf(request.getMethod()), pathAndQuery, authorization, body, (_, answer) -> {
                response.setStatus(answer.getStatusCode().value());

                for (String header : ANSWER_HEADERS) {
                    String value = answer.getHeaders().getFirst(header);

                    if (value != null) {
                        response.setHeader(header, value);
                    }
                }

                answer.getBody().transferTo(response.getOutputStream());

                return response;
            });
        } catch (ResourceAccessException resourceAccessException) {
            log.error("A 3D model request could not be passed on: {}", resourceAccessException.getMessage());

            if (!response.isCommitted()) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "3D models are unavailable right now", resourceAccessException);
            }
        }
    }
}
