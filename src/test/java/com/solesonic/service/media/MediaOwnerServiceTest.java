package com.solesonic.service.media;

import com.solesonic.model.media.MediaOwner;
import com.solesonic.repository.image.GeneratedImageRepository;
import com.solesonic.repository.model3d.Generated3dModelRepository;
import com.solesonic.repository.video.GeneratedVideoRepository;
import com.solesonic.service.user.UserProfileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MediaOwnerServiceTest {

    private static final UUID ADA = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID NAMELESS = UUID.fromString("00000000-0000-0000-0000-0000000000a3");

    @Mock
    private GeneratedImageRepository generatedImageRepository;
    @Mock
    private GeneratedVideoRepository generatedVideoRepository;
    @Mock
    private Generated3dModelRepository generated3dModelRepository;
    @Mock
    private UserProfileService userProfileService;

    @InjectMocks
    private MediaOwnerService mediaOwnerService;

    @Test
    void listsImageVideoAnd3dModelOwnersOnceEachByUsernameWithTheNamelessLast() {
        when(generatedImageRepository.findOwnerIds()).thenReturn(List.of(NAMELESS, BOB));
        when(generatedVideoRepository.findOwnerIds()).thenReturn(List.of(BOB));
        when(generated3dModelRepository.findOwnerIds()).thenReturn(List.of(BOB, ADA));
        when(userProfileService.usernames(Set.of(NAMELESS, BOB, ADA))).thenReturn(Map.of(ADA, "ada", BOB, "Bob"));

        assertThat(mediaOwnerService.owners()).containsExactly(
                new MediaOwner(ADA, "ada"),
                new MediaOwner(BOB, "Bob"),
                new MediaOwner(NAMELESS, null));
    }

    @Test
    void listsNobodyWhenThereIsNoMedia() {
        when(generatedImageRepository.findOwnerIds()).thenReturn(List.of());
        when(generatedVideoRepository.findOwnerIds()).thenReturn(List.of());
        when(generated3dModelRepository.findOwnerIds()).thenReturn(List.of());
        when(userProfileService.usernames(Set.of())).thenReturn(Map.of());

        assertThat(mediaOwnerService.owners()).isEmpty();
    }
}
