package com.solesonic.model.video;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

/**
 * Stores {@link VideoStatus} lower case, as the column's check constraint and the video API spell it.
 */
@Converter(autoApply = true)
public class VideoStatusConverter implements AttributeConverter<VideoStatus, String> {

    @Override
    public String convertToDatabaseColumn(VideoStatus videoStatus) {
        return videoStatus == null ? null : videoStatus.value();
    }

    @Override
    public VideoStatus convertToEntityAttribute(String value) {
        return value == null ? null : VideoStatus.of(value);
    }
}
