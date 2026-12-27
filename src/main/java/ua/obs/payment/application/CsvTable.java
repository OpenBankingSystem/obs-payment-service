package ua.obs.payment.application;

import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;
import ua.obs.payment.domain.PaymentProblem;

/** RFC 4180 text as spreadsheets save it: UTF-8 or Windows-1251, separated by semicolon, comma or tab. */
final class CsvTable {
    record Row(int line, Map<String, String> values) {
        String get(String column) { return values.get(column); }
    }
    private final Set<String> columns;
    private final List<Row> rows;
    private CsvTable(Set<String> columns, List<Row> rows) { this.columns = columns; this.rows = rows; }
    Set<String> columns() { return columns; }
    List<Row> rows() { return rows; }

    static CsvTable read(byte[] content, int maximumRows) {
        String text = decode(content);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        var records = parse(text, separator(text));
        if (records.isEmpty()) throw new PaymentProblem(400, "IMPORT_FILE_EMPTY");
        var header = records.getFirst().fields().stream().map(name -> name.strip().toLowerCase(Locale.ROOT)).toList();
        var named = header.stream().filter(name -> !name.isEmpty()).toList();
        if (Set.copyOf(named).size() != named.size()) throw new PaymentProblem(400, "IMPORT_DUPLICATE_COLUMN");
        var rows = new ArrayList<Row>();
        for (var line : records.subList(1, records.size())) {
            if (line.fields().stream().allMatch(String::isBlank)) continue;
            // A shifted line would put values into the wrong requisites.
            if (line.fields().size() > header.size() && line.fields().subList(header.size(), line.fields().size()).stream().anyMatch(value -> !value.isBlank()))
                throw new PaymentProblem(400, "IMPORT_LINE_TOO_LONG");
            var values = new HashMap<String, String>();
            for (int i = 0; i < Math.min(header.size(), line.fields().size()); i++) {
                String value = line.fields().get(i).strip();
                if (!header.get(i).isEmpty() && !value.isEmpty()) values.put(header.get(i), value);
            }
            rows.add(new Row(line.number(), values));
            if (rows.size() > maximumRows) throw new PaymentProblem(400, "IMPORT_TOO_MANY_ROWS");
        }
        if (rows.isEmpty()) throw new PaymentProblem(400, "IMPORT_FILE_EMPTY");
        return new CsvTable(new LinkedHashSet<>(named), rows);
    }
    private static String decode(byte[] content) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException notUtf8) { return new String(content, Charset.forName("windows-1251")); }
    }
    private static char separator(String text) {
        int end = text.indexOf('\n'); String header = end < 0 ? text : text.substring(0, end);
        char best = ';'; long most = 0;
        for (char candidate : new char[] {';', ',', '\t'}) {
            long count = header.chars().filter(c -> c == candidate).count();
            if (count > most) { best = candidate; most = count; }
        }
        return best;
    }
    private record Line(int number, List<String> fields) {}
    private static List<Line> parse(String text, char separator) {
        var lines = new ArrayList<Line>(); var fields = new ArrayList<String>(); var field = new StringBuilder();
        boolean quoted = false; int number = 1, started = 1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '\n') number++;
                if (c != '"') field.append(c);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') { field.append('"'); i++; }
                else quoted = false;
            } else if (c == '"' && field.toString().isBlank()) { field.setLength(0); quoted = true; }
            else if (c == separator) { fields.add(field.toString()); field.setLength(0); }
            else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                fields.add(field.toString()); field.setLength(0);
                lines.add(new Line(started, List.copyOf(fields))); fields.clear(); started = ++number;
            } else field.append(c);
        }
        if (quoted) throw new PaymentProblem(400, "IMPORT_UNCLOSED_QUOTE");
        if (!field.isEmpty() || !fields.isEmpty()) { fields.add(field.toString()); lines.add(new Line(started, List.copyOf(fields))); }
        return lines;
    }
}
