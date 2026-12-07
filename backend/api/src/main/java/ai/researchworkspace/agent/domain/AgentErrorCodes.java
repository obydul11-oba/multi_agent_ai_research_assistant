package ai.researchworkspace.agent.domain;

/** Error codes of agent catalog operations (blueprint Ch.9.4, Ch.20.5). */
public final class AgentErrorCodes {
    /** A published version is immutable: same id and version with a different manifest hash (Ch.9.4). */
    public static final String VERSION_IMMUTABLE = "VERSION_IMMUTABLE";
    public static final String INVALID_MANIFEST = "INVALID_MANIFEST";
    public static final String AGENT_VERSION_NOT_FOUND = "AGENT_VERSION_NOT_FOUND";
    public static final String NO_CURRENT_VERSION = "NO_CURRENT_VERSION";

    private AgentErrorCodes() {}
}
