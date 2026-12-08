package ai.researchworkspace.agent.domain;

import java.util.List;

/** Answer of the runtime's {@code POST /internal/v1/embeddings} (Ch.19.4): one vector per text, and the model. */
public record Embeddings(String model, int dimensions, List<List<Double>> vectors) {}
