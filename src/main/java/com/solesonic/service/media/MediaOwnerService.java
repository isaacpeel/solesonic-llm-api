package com.solesonic.service.media;

import com.solesonic.model.media.MediaOwner;
import com.solesonic.repository.image.GeneratedImageRepository;
import com.solesonic.repository.video.GeneratedVideoRepository;
import com.solesonic.service.user.UserProfileService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Who owns generated media, for the {@code image-admin} gallery's user filter: everyone with at least
 * one image or video, by username, those without a recorded username last.
 */
@Service
public class MediaOwnerService {

    private final GeneratedImageRepository generatedImageRepository;
    private final GeneratedVideoRepository generatedVideoRepository;
    private final UserProfileService userProfileService;

    public MediaOwnerService(GeneratedImageRepository generatedImageRepository,
                             GeneratedVideoRepository generatedVideoRepository,
                             UserProfileService userProfileService) {
        this.generatedImageRepository = generatedImageRepository;
        this.generatedVideoRepository = generatedVideoRepository;
        this.userProfileService = userProfileService;
    }

    @Transactional(readOnly = true)
    public List<MediaOwner> owners() {
        Set<UUID> ownerIds = new LinkedHashSet<>(generatedImageRepository.findOwnerIds());
        ownerIds.addAll(generatedVideoRepository.findOwnerIds());

        Map<UUID, String> usernames = userProfileService.usernames(ownerIds);

        return ownerIds.stream()
                .map(ownerId -> new MediaOwner(ownerId, usernames.get(ownerId)))
                .sorted(Comparator.comparing(MediaOwner::username, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                        .thenComparing(MediaOwner::userId))
                .toList();
    }
}
