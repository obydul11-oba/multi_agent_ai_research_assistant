/**
 * Documents: uploads, versions, ingestion callbacks. Owns: documents, document_versions, ingestion_jobs, document_chunks, chunk_embeddings. Never parses PDFs in Java. (Ch.15, Ch.22)
 *
 * <p>Layers: {@code web} (presentation) -&gt; {@code service} (business) -&gt; {@code repository} (data);
 * {@code domain} holds types shared by all three.
 */
package ai.researchworkspace.document;
