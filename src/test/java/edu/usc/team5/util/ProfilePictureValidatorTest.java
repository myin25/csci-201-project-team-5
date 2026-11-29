package edu.usc.team5.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProfilePictureValidatorTest {

    @Test
    void acceptsSmallPngJpegAndWebpDataUrls() {
        assertTrue(Validator.isValidProfilePicture("data:image/png;base64,iVBORw0KGgo="));
        assertTrue(Validator.isValidProfilePicture("data:image/jpeg;base64,/9j/4AAQ"));
        assertTrue(Validator.isValidProfilePicture("data:image/webp;base64,UklGRg=="));
    }

    @Test
    void rejectsAnythingThatIsNotAnImageDataUrl() {
        assertFalse(Validator.isValidProfilePicture(null));
        assertFalse(Validator.isValidProfilePicture(""));
        assertFalse(Validator.isValidProfilePicture("https://example.com/me.png"));
        assertFalse(Validator.isValidProfilePicture("javascript:alert(1)"));
        assertFalse(Validator.isValidProfilePicture("data:text/html;base64,PGh0bWw+"));
        assertFalse(Validator.isValidProfilePicture("data:image/png;base64,not base64!"));
    }

    @Test
    void rejectsSvgBecauseItCanCarryScripts() {
        assertFalse(Validator.isValidProfilePicture("data:image/svg+xml;base64,PHN2Zz4="));
    }

    @Test
    void rejectsPicturesTooBigForTheColumn() {
        String prefix = "data:image/png;base64,";
        assertTrue(Validator.isValidProfilePicture(prefix + "A".repeat(Validator.MAX_PICTURE_LENGTH - prefix.length())));
        assertFalse(Validator.isValidProfilePicture(prefix + "A".repeat(Validator.MAX_PICTURE_LENGTH)));
    }
}
