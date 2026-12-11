package ai.pickyour.core.preview

/**
 * Why a resolution refused. The `encoded` wire forms are PROVISIONAL: they are
 * this module's choice until the service owner publishes a refusal vocabulary,
 * so every value here may be renamed in a later contract version.
 */
enum class ShareRefusal(val encoded: String) {
    INVALID_INPUT("invalid_input"),
    UNSUPPORTED_VERSION("unsupported_version"),
    SCHEMA_MISMATCH("schema_mismatch"),
    BUILD_MISMATCH("build_mismatch"),
    LOCK_MISMATCH("lock_mismatch"),
    REPORT_MISSING("report_missing"),
}
