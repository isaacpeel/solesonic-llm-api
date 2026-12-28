package com.solesonic.service.media;

import com.solesonic.model.media.MediaOwner;
import com.solesonic.repository.image.GeneratedImageRepository;
import com.solesonic.repository.model3d.Generated3dModelRepository;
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
 * one image, video or 3D model, by username, those without a recorded username last.
 */
@Service
public class MediaOwnerService {

    private final GeneratedImageRepository generatedImageRepository;
    private final GeneratedVideoRepository generatedVideoRepository;
    private final Generated3dModelRepository generated3dModelRepository;
    private final UserProfileService userProfileService;

    public MediaOwnerService(GeneratedImageRepository generatedImageRepository,
                             GeneratedVideoRepository generatedVideoRepository,
                             Generated3dModelRepository generated3dModelRepository,
                             UserProfileService userProfileService) {
        this.generatedImageRepository = generatedImageRepository;
        this.generatedVideoRepository = generatedVideoRepository;
        this.generated3dModelRepository = generated3dModelRepository;
        this.userProfileService = userProfileService;
    }

    @Transactional(readOnly = true)
    public List<MediaOwner> owners() {
        Set<UUID> ownerIds = new LinkedHashSet<>(generatedImageRepository.findOwnerIds());
        ownerIds.addAll(generatedVideoRepository.findOwnerIds());
        ownerIds.addAll(generated3dModelRepository.findOwnerIds());

        Map<UUID, String> usernames = userProfileService.usernames(ownerIds);

        return ownerIds.stream()
                .map(ownerId -> new MediaOwner(ownerId, usernames.get(ownerId)))
                .sorted(Comparator.comparing(MediaOwner::username, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
                        .thenComparing(MediaOwner::userId))
                .toList();
    }
}
