package ai.researchworkspace.recommendation.domain;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Recommendation request limits (prefix {@code rw.recommendation}; Ch.25 "per user on recommendations"). */
@ConfigurationProperties("rw.recommendation")
public record RecommendationLimits(Integer perUserPerHour) {
    public static final int TEXT_MIN = 10;
    public static final int TEXT_MAX = 4000;

    public RecommendationLimits {
        perUserPerHour = perUserPerHour == null ? 30 : perUserPerHour;
    }
}
