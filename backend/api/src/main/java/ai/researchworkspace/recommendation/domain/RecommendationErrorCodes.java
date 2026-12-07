package ai.researchworkspace.recommendation.domain;

/** Stable error codes of the recommendation API (blueprint Ch.20.6). */
public final class RecommendationErrorCodes {
    /** The analyzer judged the request not to be research work (422, with the stored requestId). */
    public static final String OUT_OF_SCOPE = "OUT_OF_SCOPE";
    /** The recommendation was already selected or dismissed (409). */
    public static final String ALREADY_DECIDED = "ALREADY_DECIDED";

    private RecommendationErrorCodes() {}
}
