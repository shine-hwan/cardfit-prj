package com.cardfit.app;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns RCS "카드 메시지" (rich card) content into plain text the approval parser can read.
 * Rich cards are stored and delivered as JSON (title, description, suggestion buttons...).
 * Only text values are kept; URLs, ids and button actions are dropped. Pure Java so it can be tested.
 */
public final class RichMessageText {
    private static final Pattern STRING_VALUE = Pattern.compile("\"([A-Za-z_][A-Za-z0-9_]*)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    /** Keys whose values are never visible card text. */
    private static final Pattern SKIP_KEY = Pattern.compile(
            "(?i).*(url|uri|id|type|mime|media|thumbnail|height|width|orientation|alignment|postback|data|action|layout|version|style|encoding|size|code)$");

    private RichMessageText() {}

    /** Plain text for any message body: JSON rich cards are flattened, other text is returned as is. */
    public static String toPlainText(String body) {
        if (body == null) return "";
        String trimmed = body.trim();
        if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) return body;
        List<String> parts = new ArrayList<>();
        Matcher m = STRING_VALUE.matcher(trimmed);
        while (m.find()) {
            String key = m.group(1), value = unescape(m.group(2)).trim();
            if (value.isEmpty() || SKIP_KEY.matcher(key).matches()) continue;
            if (value.matches("(?i)^(https?://|www\\.|data:|tel:|content://).*")) continue;
            parts.add(value);
        }
        return parts.isEmpty() ? body : join(parts);
    }

    /** Joins text pieces line by line, dropping blanks and exact repeats while keeping order. */
    public static String join(Iterable<String> pieces) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String piece : pieces) {
            if (piece == null) continue;
            for (String line : piece.split("\\r?\\n")) {
                String t = line.trim();
                if (!t.isEmpty()) unique.add(t);
            }
        }
        // Drop a line already contained in a longer line (notification text often repeats the big text).
        List<String> kept = new ArrayList<>();
        for (String line : unique) {
            boolean covered = false;
            for (String other : unique) if (other != line && other.length() > line.length() && other.contains(line)) { covered = true; break; }
            if (!covered) kept.add(line);
        }
        return String.join("\n", kept);
    }

    private static String unescape(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '\\' || i + 1 >= s.length()) { out.append(c); continue; }
            char n = s.charAt(++i);
            switch (n) {
                case 'n': out.append('\n'); break;
                case 'r': break;
                case 't': out.append(' '); break;
                case 'u':
                    if (i + 4 < s.length()) {
                        try { out.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; break; }
                        catch (NumberFormatException ignored) { }
                    }
                    out.append('u'); break;
                default: out.append(n);
            }
        }
        return out.toString();
    }
}
