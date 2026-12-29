package com.solesonic.api.flags;

import com.solesonic.scope.UserRequestContext;
import com.solesonic.service.flags.UnleashFeatureFlags;
import io.getunleash.FakeUnleash;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class FeatureFlagControllerTest {
    private static final UUID USER = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final UUID OTHER_USER = UUID.fromString("20000000-0000-0000-0000-000000000002");

    private final FakeUnleash fakeUnleash = new FakeUnleash();
    private final UserRequestContext userRequestContext = new UserRequestContext();
    private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new FeatureFlagController(
            new UnleashFeatureFlags(fakeUnleash, "solesonic-llm-api", "production"), userRequestContext)).build();

    @BeforeEach
    void setUp() {
        userRequestContext.setUserId(USER);
    }

    @Test
    void followsAnyFlagByName() throws Exception {
        fakeUnleash.enable("media-details");
        expect("media-details", true);

        fakeUnleash.disable("media-details");
        expect("media-details", false);
    }

    @Test
    void theFlagIsEvaluatedForTheSignedInUser() throws Exception {
        fakeUnleash.conditionallyEnable(context -> context.getUserId().filter(USER.toString()::equals).isPresent(),
                "media-details");
        expect("media-details", true);

        userRequestContext.setUserId(OTHER_USER);
        expect("media-details", false);
    }

    @Test
    void anUnknownFlagIsOff() throws Exception {
        expect("no-such-flag", false);
    }

    private void expect(String name, boolean enabled) throws Exception {
        mockMvc.perform(get("/feature-flags/{name}", name))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.enabled").value(enabled));
    }
}
