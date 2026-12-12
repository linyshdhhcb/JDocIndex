package dev.docindex.api;

/** Automatic publication requires an explicit opt-in and an independently verified report. */
public enum ReviewPolicy {
    MANUAL,
    VERIFIED,
    ALLOW_UNPAGED
}
