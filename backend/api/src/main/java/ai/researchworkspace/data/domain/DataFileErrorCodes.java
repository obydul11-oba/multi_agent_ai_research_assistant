package ai.researchworkspace.data.domain;

/** Error codes of the data file routes (Ch.20.1 problem details). */
public final class DataFileErrorCodes {
    /** The same content is already in the project. */
    public static final String DUPLICATE_DATA_FILE = "DUPLICATE_DATA_FILE";
    /** Complete was called before the file was PUT to storage. */
    public static final String UPLOAD_MISSING = "UPLOAD_MISSING";
    /** The data file is still pending or was rejected. */
    public static final String DATA_FILE_NOT_READY = "DATA_FILE_NOT_READY";

    /** The project already holds the maximum number of data files. */
    public static final String QUOTA_EXCEEDED = "QUOTA_EXCEEDED";
    /** The uploaded bytes did not match the registration or are not a usable CSV file. */
    public static final String FILE_REJECTED = "FILE_REJECTED";
    /** An unfinished run reads this file. */
    public static final String DATA_FILE_IN_USE = "DATA_FILE_IN_USE";

    private DataFileErrorCodes() {}
}
