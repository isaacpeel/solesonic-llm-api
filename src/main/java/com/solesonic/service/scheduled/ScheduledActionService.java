package com.solesonic.service.scheduled;

import com.solesonic.exception.scheduled.ScheduledActionException;
import com.solesonic.model.scheduled.ActionKind;
import com.solesonic.model.scheduled.ActionRepeat;
import com.solesonic.model.scheduled.ActionStatus;
import com.solesonic.model.scheduled.ScheduledAction;
import com.solesonic.model.scheduled.ScheduledActionSummary;
import com.solesonic.model.scheduled.ScheduledActionUpdateRequest;
import com.solesonic.repository.scheduled.ScheduledActionRepository;
import com.solesonic.security.SecurityConfig;
import com.solesonic.service.user.UserPreferencesService;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * A user's scheduled actions, always for exactly one user: another user's action is the same as one that doesn't exist.
 */
@Service
public class ScheduledActionService {
    private static final Logger log = LoggerFactory.getLogger(ScheduledActionService.class);

    static final int MAX_TITLE_CHARACTERS = 120;
    static final int MAX_INSTRUCTIONS_CHARACTERS = 4000;
    static final int MAX_ACTIONS = 50;

    /** A one-time action only just past still runs: "in a minute" can be past by the time it is approved. */
    static final Duration JUST_PAST = Duration.ofMinutes(15);

    static final String WEB_AUTHORITY = SecurityConfig.ROLE + "mcp-web-search";
    static final String GMAIL_AUTHORITY = SecurityConfig.ROLE + "mcp-gmail-list";

    private final ScheduledActionRepository repository;
    private final UserPreferencesService userPreferencesService;
    private final Clock clock;

    public ScheduledActionService(ScheduledActionRepository repository, UserPreferencesService userPreferencesService, Clock clock) {
        this.repository = repository;
        this.userPreferencesService = userPreferencesService;
        this.clock = clock;
    }

    /** What a new action would be, checked but not saved, so that it can be shown for approval. */
    public ScheduledAction draft(UUID userId, ActionKind kind, String title, String instructions, LocalDateTime startsAt, ActionRepeat repeats,
                                 Authentication authentication) {
        if (kind == null || startsAt == null) {
            throw ScheduledActionException.invalid("A kind and a start time are required.");
        }

        if (repository.countByUserId(userId) >= MAX_ACTIONS) {
            throw ScheduledActionException.limitReached(MAX_ACTIONS);
        }

        ZonedDateTime now = ZonedDateTime.now(clock);

        ScheduledAction action = new ScheduledAction();
        action.setUserId(userId);
        action.setKind(kind);
        action.setTitle(required(title, MAX_TITLE_CHARACTERS, "title"));
        action.setInstructions(required(instructions, MAX_INSTRUCTIONS_CHARACTERS, "instructions"));
        action.setStartsAt(startsAt);
        action.setRepeats(ObjectUtils.getIfNull(repeats, ActionRepeat.ONCE));
        action.setStatus(ActionStatus.ACTIVE);
        action.setWebAllowed(holds(authentication, WEB_AUTHORITY));
        action.setGmailAllowed(holds(authentication, GMAIL_AUTHORITY));
        action.setNextRunAt(nextRun(action, now));
        action.setCreated(now);
        action.setUpdated(now);

        return action;
    }

    @Transactional
    public ScheduledActionSummary save(ScheduledAction draft) {
        ScheduledAction saved = repository.save(draft);
        log.info("Scheduled {} {} for user {}", saved.getKind(), saved.getId(), saved.getUserId());

        return ScheduledActionSummary.of(saved);
    }

    @Transactional(readOnly = true)
    public List<ScheduledActionSummary> list(UUID userId) {
        return repository.findByUserIdOrderByNextRunAtAsc(userId).stream().map(ScheduledActionSummary::of).toList();
    }

    /** Changing the time or repeat, or resuming, works out the next run again. */
    @Transactional
    public ScheduledActionSummary update(UUID userId, UUID actionId, ScheduledActionUpdateRequest request, Authentication authentication) {
        if (request == null || ObjectUtils.allNull(request.title(), request.instructions(), request.startsAt(), request.repeats(), request.status())) {
            throw ScheduledActionException.invalid("Nothing to change.");
        }

        ScheduledAction action = owned(userId, actionId);
        ZonedDateTime now = ZonedDateTime.now(clock);
        boolean resumed = request.status() == ActionStatus.ACTIVE && action.getStatus() == ActionStatus.PAUSED;

        if (request.title() != null) {
            action.setTitle(required(request.title(), MAX_TITLE_CHARACTERS, "title"));
        }

        if (request.instructions() != null) {
            action.setInstructions(required(request.instructions(), MAX_INSTRUCTIONS_CHARACTERS, "instructions"));
        }

        action.setStartsAt(ObjectUtils.getIfNull(request.startsAt(), action.getStartsAt()));
        action.setRepeats(ObjectUtils.getIfNull(request.repeats(), action.getRepeats()));
        action.setStatus(ObjectUtils.getIfNull(request.status(), action.getStatus()));

        if (request.startsAt() != null || request.repeats() != null || resumed) {
            action.setNextRunAt(nextRun(action, now));
            action.setFailures(0);
        }

        action.setWebAllowed(holds(authentication, WEB_AUTHORITY));
        action.setGmailAllowed(holds(authentication, GMAIL_AUTHORITY));
        action.setUpdated(now);

        return ScheduledActionSummary.of(repository.save(action));
    }

    @Transactional
    public ScheduledActionSummary delete(UUID userId, UUID actionId) {
        ScheduledAction action = owned(userId, actionId);
        repository.delete(action);
        log.info("Deleted scheduled action {} for user {}", actionId, userId);

        return ScheduledActionSummary.of(action);
    }

    /** An account that is gone or disabled has nothing run for it. */
    @Transactional
    public void pauseAll(UUID userId) {
        repository.pauseAll(userId, ZonedDateTime.now(clock));
    }

    private ZonedDateTime nextRun(ScheduledAction action, ZonedDateTime now) {
        ZonedDateTime after = action.getRepeats() == ActionRepeat.ONCE ? now.minus(JUST_PAST) : now;
        Optional<ZonedDateTime> next = ActionSchedule.next(action.getStartsAt(), action.getRepeats(),
                userPreferencesService.getZone(action.getUserId()), after);

        return next.orElseThrow(() -> ScheduledActionException.invalid("That time has already passed. Pick a time in the future."));
    }

    private ScheduledAction owned(UUID userId, UUID actionId) {
        return repository.lockByIdAndUserId(actionId, userId).orElseThrow(ScheduledActionException::notFound);
    }

    private static boolean holds(Authentication authentication, String authority) {
        return authentication != null && authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(authority::equals);
    }

    private static String required(String text, int maxCharacters, String field) {
        String stripped = StringUtils.strip(text);

        if (StringUtils.isBlank(stripped)) {
            throw ScheduledActionException.invalid("The " + field + " must not be blank.");
        }

        if (stripped.length() > maxCharacters) {
            throw ScheduledActionException.invalid("The " + field + " must be " + maxCharacters + " characters or fewer.");
        }

        return stripped;
    }
}
