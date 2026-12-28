package com.solesonic.tools;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UndatedWebResultToolCallbackTest {

    @Test
    void theResultEndsWithTheNoteAndKeepsWhatTheToolReturned() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolContext toolContext = new ToolContext(Map.of());
        when(delegate.call("{\"urls\":[\"https://www.nba.com/standings\"]}", toolContext)).thenReturn("{\"results\":[]}");

        String result = new UndatedWebResultToolCallback(delegate)
                .call("{\"urls\":[\"https://www.nba.com/standings\"]}", toolContext);

        assertThat(result).isEqualTo("{\"results\":[]}" + UndatedWebResultToolCallback.NOTE);
        assertThat(UndatedWebResultToolCallback.NOTE).contains("don't date it with today's date");
    }

    @Test
    void theToolIsDescribedAsTheOneItWraps() {
        ToolCallback delegate = mock(ToolCallback.class);
        ToolDefinition definition = ToolDefinition.builder().name("web_extract_content").description("Extracts")
                .inputSchema("{}").build();
        when(delegate.getToolDefinition()).thenReturn(definition);

        assertThat(new UndatedWebResultToolCallback(delegate).getToolDefinition()).isSameAs(definition);
    }
}
