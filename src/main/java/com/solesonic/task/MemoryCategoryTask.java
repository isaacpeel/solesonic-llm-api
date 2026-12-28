package com.solesonic.task;

import com.solesonic.service.memory.MemoryCategoryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Categorises whatever has no categories for its current text: new and edited memories, and on first
 * deploy every memory there is. Drains at {@code batch-size} memories per tick.
 */
@Component
@ConditionalOnProperty(name = "solesonic.llm.memory.category.enabled", havingValue = "true")
public class MemoryCategoryTask {
    private static final Logger log = LoggerFactory.getLogger(MemoryCategoryTask.class);

    private final MemoryCategoryService memoryCategoryService;

    public MemoryCategoryTask(MemoryCategoryService memoryCategoryService) {
        this.memoryCategoryService = memoryCategoryService;
    }

    @Scheduled(cron = "${solesonic.llm.memory.category.cron}")
    public void categorise() {
        log.debug("Categorising memories");

        try {
            memoryCategoryService.categoriseWaiting();
        } catch (RuntimeException exception) {
            log.warn("Could not categorise memories, retrying next tick ({})", exception.getClass().getSimpleName());
        }
    }
}
