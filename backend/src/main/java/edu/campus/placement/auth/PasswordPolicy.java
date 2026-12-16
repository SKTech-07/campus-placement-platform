package edu.campus.placement.auth;

import edu.campus.placement.common.ApiFailure;
import java.nio.charset.StandardCharsets;

final class PasswordPolicy {
    static void validate(String value) {
        int bytes = value == null ? 0 : value.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < 8 || bytes > 72 || !value.codePoints().anyMatch(Character::isUpperCase)
                || !value.codePoints().anyMatch(Character::isLowerCase) || !value.codePoints().anyMatch(Character::isDigit)) {
            throw ApiFailure.invalid("password","Use 8–72 UTF-8 bytes with uppercase, lowercase and a digit");
        }
    }
}
