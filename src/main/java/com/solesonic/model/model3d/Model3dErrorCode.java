package com.solesonic.model.model3d;

/**
 * The closed set of 3D model failures, each with user-safe text. The raw detail is logged server-side only.
 */
public enum Model3dErrorCode {

    INVALID_PROMPT("Describe the 3D model you want before generating one."),

    INVALID_SIZE("That size is not available. The longest side can be 10 to 1000 mm."),

    INVALID_REFERENCE_IMAGE("That image could not be used. Use a PNG, JPEG or WebP image."),

    /**
     * The pictures for one sculpt show more than one object.
     */
    DIFFERENT_OBJECTS("Those pictures show different objects. Send pictures of one object at a time."),

    /**
     * The model to change is gone, or is no closed solid.
     */
    INVALID_SOURCE_MODEL("That 3D model could not be read. Use an STL, 3MF or STEP file of a closed solid, or a finished model of this chat."),

    /**
     * The user already has one being made, or the service's queue is full.
     */
    RATE_LIMITED("A 3D model is already being made. Wait for it to finish, then try again."),

    BACKEND_UNAVAILABLE("3D model generation is unavailable right now. Please try again shortly."),

    /**
     * A sculpt that did not come out as one closed solid.
     */
    NOT_PRINTABLE("The result was not a printable solid. Try again, or use a simpler picture of one whole object."),

    /**
     * No design for a part passed its own checks.
     */
    DESIGN_FAILED("No design passed its checks. Try a simpler part, or give more of its dimensions."),

    /**
     * No change to a model passed its own checks.
     */
    EDIT_FAILED("The change did not pass its checks. Try one change at a time, and say where it goes, with sizes."),

    GENERATION_FAILED("The 3D model could not be generated. Please try again."),

    GENERATION_TIMEOUT("The 3D model took too long to generate. Please try again.");

    private final String userMessage;

    Model3dErrorCode(String userMessage) {
        this.userMessage = userMessage;
    }

    public String userMessage() {
        return userMessage;
    }
}
