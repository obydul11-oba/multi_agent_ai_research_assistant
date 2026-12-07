package ai.researchworkspace.project.domain;

/** Error codes of the project endpoints (blueprint Ch.20.4). */
public final class ProjectErrorCodes {
    public static final String PROJECT_LIMIT = "PROJECT_LIMIT";
    public static final String PROJECT_ARCHIVED = "PROJECT_ARCHIVED";
    public static final String VERSION_CONFLICT = "VERSION_CONFLICT";
    public static final String PRECONDITION_REQUIRED = "PRECONDITION_REQUIRED";
    public static final String ACTIVE_EXECUTIONS = "ACTIVE_EXECUTIONS";
    public static final String CONFIRMATION_MISMATCH = "CONFIRMATION_MISMATCH";
    public static final String INVALID_MESSAGE_REF = "INVALID_MESSAGE_REF";

    private ProjectErrorCodes() {}
}
