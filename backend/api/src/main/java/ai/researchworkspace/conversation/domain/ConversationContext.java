package ai.researchworkspace.conversation.domain;

import java.util.List;

/**
 * The conversation part of an execution's context (blueprint Ch.8.2): the rolling summary and the seq it covers, the
 * last messages verbatim, and the older messages the summary does not yet cover, so the runtime can extend it.
 */
public record ConversationContext(String summary, long summaryThroughSeq, List<Message> recent, List<Message> pending) {
    public static final int SUMMARY_MAX = 8_000;
}
