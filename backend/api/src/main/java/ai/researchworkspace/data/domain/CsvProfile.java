package ai.researchworkspace.data.domain;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads a CSV file (RFC 4180: quoted fields, doubled quotes, CRLF or LF) and describes it: rows, and per column its
 * inferred type and missing and distinct counts (D86). Comma, semicolon or tab separated, decided from the header
 * line. Pure: no I/O. Profiles only; no statistics are computed here (Ch.12.9: numbers come from
 * statistical_compute).
 */
public final class CsvProfile {
    public static final int MAX_COLUMNS = 100;
    public static final int MAX_ROWS = 200_000;
    public static final int NAME_MAX = 100;
    /** Distinct values are counted up to this many; more is reported as this number. */
    public static final int DISTINCT_CAP = 1000;
    private static final Pattern INTEGER = Pattern.compile("[-+]?\\d+");
    private static final Pattern NUMBER = Pattern.compile("[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?");
    private static final Set<String> BOOLEAN = Set.of("true", "false", "yes", "no");
    private static final Set<String> MISSING = Set.of("", "na", "n/a", "nan", "null", "none", "-");

    /** One column: {@code type} is INTEGER, NUMBER, BOOLEAN, TEXT or EMPTY (every value missing). */
    public record Column(String name, String type, int missing, int distinct) {}

    public record Profile(int rowCount, List<Column> columns, char delimiter) {}

    /** The file cannot be used; the message says why, in words for the person who uploaded it. */
    public static final class Invalid extends Exception {
        public Invalid(String message) {
            super(message);
        }
    }

    public static Profile profile(byte[] bytes) throws Invalid {
        String text = decode(bytes);
        if (text.indexOf('\0') >= 0) {
            throw new Invalid("The file contains binary data; save it as CSV text");
        }
        List<List<String>> rows = parse(text, delimiter(text));
        if (rows.isEmpty()) {
            throw new Invalid("The file is empty");
        }
        List<String> header = rows.getFirst().stream().map(String::strip).toList();
        if (header.size() > MAX_COLUMNS) {
            throw new Invalid("The file has " + header.size() + " columns; at most " + MAX_COLUMNS + " are allowed");
        }
        Set<String> seen = new HashSet<>();
        for (String name : header) {
            if (name.isEmpty() || name.length() > NAME_MAX) {
                throw new Invalid("Every column needs a name of 1-" + NAME_MAX + " characters in the first row");
            }
            if (!seen.add(name.toLowerCase(Locale.ROOT))) {
                throw new Invalid("The column name \"" + name + "\" appears twice");
            }
        }
        List<List<String>> data = rows.subList(1, rows.size());
        if (data.isEmpty()) {
            throw new Invalid("The file has a header row but no data rows");
        }
        if (data.size() > MAX_ROWS) {
            throw new Invalid("The file has more than " + MAX_ROWS + " data rows");
        }
        for (int r = 0; r < data.size(); r++) {
            if (data.get(r).size() != header.size()) {
                throw new Invalid("Row " + (r + 2) + " has " + data.get(r).size() + " values; the header has "
                        + header.size());
            }
        }
        List<Column> columns = new ArrayList<>();
        for (int c = 0; c < header.size(); c++) {
            columns.add(column(header.get(c), data, c));
        }
        return new Profile(data.size(), columns, delimiter(text));
    }

    static Column column(String name, List<List<String>> data, int c) {
        int missing = 0;
        boolean integer = true;
        boolean number = true;
        boolean bool = true;
        Set<String> distinct = new LinkedHashSet<>();
        for (List<String> row : data) {
            String v = row.get(c).strip();
            if (MISSING.contains(v.toLowerCase(Locale.ROOT))) {
                missing++;
                continue;
            }
            if (distinct.size() < DISTINCT_CAP) {
                distinct.add(v);
            }
            integer &= INTEGER.matcher(v).matches();
            number &= NUMBER.matcher(v).matches();
            bool &= BOOLEAN.contains(v.toLowerCase(Locale.ROOT));
        }
        String type = missing == data.size() ? "EMPTY" : integer ? "INTEGER" : number ? "NUMBER"
                : bool ? "BOOLEAN" : "TEXT";
        return new Column(name, type, missing, distinct.size());
    }

    /** UTF-8 (a byte order mark is dropped); anything else is refused rather than guessed. */
    static String decode(byte[] bytes) throws Invalid {
        try {
            String s = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            return s.startsWith("﻿") ? s.substring(1) : s;
        } catch (CharacterCodingException e) {
            throw new Invalid("The file is not UTF-8 text; save it as CSV UTF-8");
        }
    }

    /** The separator that occurs most often in the header line (outside quotes); a comma when none does. */
    static char delimiter(String text) {
        int end = text.indexOf('\n');
        String first = end < 0 ? text : text.substring(0, end);
        char best = ',';
        int bestCount = 0;
        for (char d : new char[] {',', ';', '\t'}) {
            int n = 0;
            boolean quoted = false;
            for (char ch : first.toCharArray()) {
                if (ch == '"') {
                    quoted = !quoted;
                } else if (ch == d && !quoted) {
                    n++;
                }
            }
            if (n > bestCount) {
                best = d;
                bestCount = n;
            }
        }
        return best;
    }

    /** RFC 4180 records; blank lines are skipped. */
    static List<List<String>> parse(String text, char delimiter) throws Invalid {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean fieldStarted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(ch);
                }
            } else if (ch == '"' && field.isEmpty()) {
                quoted = true;
                fieldStarted = true;
            } else if (ch == delimiter) {
                row.add(field.toString());
                field.setLength(0);
                fieldStarted = true;
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                if (fieldStarted || !field.isEmpty() || !row.isEmpty()) {
                    row.add(field.toString());
                    rows.add(row);
                }
                row = new ArrayList<>();
                field.setLength(0);
                fieldStarted = false;
                if (rows.size() > MAX_ROWS + 1) {
                    throw new Invalid("The file has more than " + MAX_ROWS + " data rows");
                }
            } else {
                field.append(ch);
                fieldStarted = true;
            }
        }
        if (quoted) {
            throw new Invalid("A quoted value is never closed");
        }
        if (fieldStarted || !field.isEmpty() || !row.isEmpty()) {
            row.add(field.toString());
            rows.add(row);
        }
        return rows;
    }

    private CsvProfile() {}
}
