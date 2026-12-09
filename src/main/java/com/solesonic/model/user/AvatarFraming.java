package com.solesonic.model.user;

/**
 * Where the face is in the image the client sent, as fractions of its width and height measured
 * from the top-left corner. The client maps it back to the original photo and frames a square
 * portrait around it.
 */
public record AvatarFraming(double x, double y, double width, double height) {
}
