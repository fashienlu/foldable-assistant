package com.bliss.headless;

/** Pure validation shared by virtual-display creation and the QA presentation. */
final class PresentationDisplayCheck {
    private PresentationDisplayCheck() { }

    static String failure(boolean exists, boolean valid, int displayFlags, int presentationFlag) {
        if (BuildConfig.RUST_CORE_ENABLED) {
            return switch (RustDisplayPolicy.nativeFailure(exists, valid, displayFlags, presentationFlag)) {
                case 0 -> "";
                case 1 -> "display_lookup_returned_null";
                case 2 -> "display_invalid";
                case 3 -> "display_missing_presentation_flag";
                default -> "rust_display_policy_invalid";
            };
        }
        if (!exists) return "display_lookup_returned_null";
        if (!valid) return "display_invalid";
        if (presentationFlag == 0 || (displayFlags & presentationFlag) == 0)
            return "display_missing_presentation_flag";
        return "";
    }
}
