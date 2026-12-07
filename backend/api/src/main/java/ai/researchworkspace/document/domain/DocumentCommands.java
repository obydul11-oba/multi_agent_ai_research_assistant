package ai.researchworkspace.document.domain;

import java.util.Map;
import java.util.UUID;

/**
 * The INGEST command the ingestion workers consume (Ch.19.1-19.3): identifiers only, written to the outbox in the
 * transaction that creates the job and published to {@link #STREAM} by the document relay.
 */
public final class DocumentCommands {
    public static final String STREAM = "rw:ingestion-commands";
    public static final String SCHEMA = "1";

    public static Map<String, Object> ingest(UUID ingestionJobId) {
        return Map.of("type", "INGEST", "ingestionJobId", ingestionJobId.toString(), "schema", SCHEMA);
    }

    private DocumentCommands() {}
}
