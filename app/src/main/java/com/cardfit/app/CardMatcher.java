package com.cardfit.app;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Assigns a card only when SMS details support the match.
 *
 * Score: sender number +5, exact last 4 digits +4, masked digits such as "1*2*" consistent with the
 * card's last 4 +3, issuer named at the start of the message +3, and +2 more when that issuer is
 * unique among the registered cards. A card needs at least 5 and must beat every other card.
 */
public final class CardMatcher {
    private static final Pattern MASKED_GROUP = Pattern.compile("(?<![0-9*＊xX])([0-9*＊xX]{4})(?![0-9*＊xX])");

    private CardMatcher() {}

    public static CardAccount match(List<CardAccount> cards, String sender, String content) {
        return match(cards, sender, content, true);
    }

    public static CardAccount match(List<CardAccount> cards, String sender, String content, boolean allowSingleCardFallback) {
        if (cards == null || cards.isEmpty()) return null;
        String text = (sender == null ? "" : sender) + " " + (content == null ? "" : content);
        String normalizedSender = normalize(sender);
        String senderDigits = normalizedSender.replaceAll("\\D", "");
        String detectedIssuer = BankNoticeParser.issuer(content == null || content.isEmpty() ? text : content);
        boolean issuerAtStart = BankNoticeParser.issuerNearStart(content == null ? text : content, detectedIssuer);

        CardAccount best = null; int bestScore = 0; boolean tied = false;
        for (CardAccount card : cards) {
            int score = 0;
            String four = cardFour(card);
            if (!four.isEmpty()) {
                if (isDigits(four) && Pattern.compile("(?<!\\d)" + Pattern.quote(four) + "(?!\\d)").matcher(text).find()) score += 4;
                else if (maskedMatches(text, four)) score += 3;
            }
            String configuredSender = normalize(card.smsSender);
            if (!configuredSender.isEmpty()) {
                String configuredDigits = configuredSender.replaceAll("\\D", "");
                boolean senderMatches = configuredSender.equals(normalizedSender)
                        || (configuredDigits.length() >= 7 && senderDigits.length() >= 7
                        && (configuredDigits.endsWith(senderDigits) || senderDigits.endsWith(configuredDigits)));
                if (senderMatches) score += 5;
            }
            if (issuerAtStart && sameIssuer(card.issuer, detectedIssuer)) {
                score += 3;
                if (uniqueIssuer(cards, detectedIssuer)) score += 2;
            }
            if (score >= 5 && score > bestScore) { best = card; bestScore = score; tied = false; }
            else if (score >= 5 && score == bestScore) tied = true;
        }
        if (!tied && best != null) return best;
        return allowSingleCardFallback && cards.size() == 1 ? cards.get(0) : null;
    }

    /**
     * Strict rule for auto-registration and monthly import: the message must name the card's issuer
     * (at the start of the message) AND show the card's last 4 digits — exactly, or masked like "1*2*"
     * with every visible digit in place. Sender numbers are not used. Returns null when no registered
     * card qualifies, or when more than one does (ambiguous).
     */
    public static CardAccount matchRegistered(List<CardAccount> cards, String sender, String content) {
        if (cards == null || cards.isEmpty()) return null;
        String body = content == null ? "" : content;
        String text = (sender == null ? "" : sender) + "\n" + body;
        String detectedIssuer = BankNoticeParser.issuer(body);
        boolean atStart = BankNoticeParser.issuerNearStart(body, detectedIssuer);
        if (detectedIssuer.isEmpty() || !atStart) {
            // Some message apps put the card company in the sender name instead of the body.
            detectedIssuer = BankNoticeParser.issuer(text);
            atStart = BankNoticeParser.issuerNearStart(text, detectedIssuer);
        }
        if (detectedIssuer.isEmpty() || !atStart) return null;

        CardAccount found = null; int exactHits = 0, maskedHits = 0; CardAccount exactCard = null;
        for (CardAccount card : cards) {
            if (!sameIssuer(card.issuer, detectedIssuer)) continue;
            String four = cardFour(card);
            if (four.isEmpty()) continue;
            if (isDigits(four) && exactLastFour(text, four)) { exactHits++; exactCard = card; }
            else if (maskedMatches(text, four)) { maskedHits++; found = card; }
        }
        if (exactHits == 1) return exactCard;
        if (exactHits == 0 && maskedHits == 1) return found;
        return null;
    }

    /**
     * Strict match first; otherwise the card company named at the start of the message when exactly one
     * registered card has that company and no card number in the message contradicts it (e.g. KB 체크
     * "KB국민체크 홍*동님 … 사용" messages without digits). Returns null when unsure.
     */
    public static CardAccount resolve(List<CardAccount> cards, String sender, String content) {
        CardAccount strict = matchRegistered(cards, sender, content);
        if (strict != null || cards == null || cards.isEmpty()) return strict;
        String body = content == null ? "" : content;
        String text = (sender == null ? "" : sender) + "\n" + body;
        String issuer = BankNoticeParser.issuer(body);
        if (issuer.isEmpty() || !BankNoticeParser.issuerNearStart(body, issuer)) {
            issuer = BankNoticeParser.issuer(text);
            if (!BankNoticeParser.issuerNearStart(text, issuer)) return null;
        }
        CardAccount only = null;
        for (CardAccount card : cards) {
            if (!sameIssuer(card.issuer, issuer)) continue;
            if (only != null) return null; // Several cards of this company: digits are needed.
            only = card;
        }
        if (only == null) return null;
        String four = cardFour(only);
        String shown = BankNoticeParser.lastFour(body);
        if (!shown.isEmpty() && !four.isEmpty() && !compatible(four, shown)) return null; // Another card's number.
        if (!four.isEmpty() && hasMaskedGroup(text) && !maskedMatches(text, four) && !(isDigits(four) && exactLastFour(text, four))) return null;
        return only;
    }

    private static boolean hasMaskedGroup(String text) {
        Matcher m = MASKED_GROUP.matcher(text);
        while (m.find()) {
            String g = m.group(1); int digits = g.replaceAll("\\D", "").length();
            if (digits >= 2 && digits < 4) return true;
        }
        return false;
    }

    /** The 4 digits standing alone — not part of a longer number, an amount ("1,234원") or a time. */
    private static boolean exactLastFour(String text, String four) {
        return Pattern.compile("(?<![\\d,.:])" + Pattern.quote(four) + "(?![\\d,.:])(?!\\s*원)").matcher(text).find();
    }

    /**
     * A 4-character group in the message ("1*2*", "**34", "1234" …) that agrees with the card's pattern: every
     * position where both show a digit is equal, and at least 2 such positions exist. The card's own pattern
     * may be masked too (끝 4자리 "1*3*" when the card company hides digits).
     */
    private static boolean maskedMatches(String text, String four) {
        Matcher m = MASKED_GROUP.matcher(text);
        while (m.find()) {
            String g = m.group(1).replace('＊', '*').replace('x', '*').replace('X', '*');
            if (isDigits(g)) {
                if (isDigits(four)) continue; // Both fully visible: only the strict exact rule applies.
                // A bare number next to an amount/time is not a card number.
                char before = m.start() > 0 ? text.charAt(m.start() - 1) : ' ';
                String after = text.substring(m.end()).trim();
                if (before == ',' || before == '.' || before == ':' || after.startsWith("원") || after.startsWith(",")) continue;
            }
            if (compatible(four, g)) return true;
        }
        return false;
    }

    /** Both 4-character patterns agree on every position where both show a digit, with at least 2 such positions. */
    static boolean compatible(String a, String b) {
        if (a == null || b == null || a.length() != 4 || b.length() != 4) return false;
        int both = 0;
        for (int i = 0; i < 4; i++) {
            char x = a.charAt(i), y = b.charAt(i);
            if (Character.isDigit(x) && Character.isDigit(y)) { if (x != y) return false; both++; }
        }
        return both >= 2;
    }

    /** The card's 끝 4자리 as 4 characters of digits and '*', or "" when not set / not 4 characters. */
    static String cardFour(CardAccount card) {
        if (card == null || card.lastFour == null) return "";
        String v = card.lastFour.replaceAll("[\\s-]", "").replace('＊', '*').replace('x', '*').replace('X', '*');
        if (v.length() != 4 || !v.matches("[0-9*]{4}")) return "";
        return v.replaceAll("\\d", "").length() > 2 ? "" : v; // Needs at least 2 visible digits.
    }

    /** First masked/plain card-number group in the message with at least 2 visible digits, e.g. "1*3*"; or "". */
    static String shownFour(String text) {
        if (text == null) return "";
        Matcher m = MASKED_GROUP.matcher(text);
        while (m.find()) {
            String g = m.group(1).replace('＊', '*').replace('x', '*').replace('X', '*');
            int digits = g.replaceAll("\\D", "").length();
            if (digits >= 2 && digits < 4) return g;
        }
        return "";
    }

    private static boolean isDigits(String s) { return s.matches("\\d{4}"); }

    static boolean sameIssuer(String cardIssuer, String detected) {
        if (detected == null || detected.isEmpty() || cardIssuer == null || cardIssuer.trim().isEmpty()) return false;
        String fromCard = BankNoticeParser.issuer(cardIssuer);
        if (!fromCard.isEmpty()) return fromCard.equals(detected);
        String a = cardIssuer.toLowerCase(Locale.KOREA).replaceAll("\\s+|카드$", "");
        String b = detected.toLowerCase(Locale.KOREA);
        return !a.isEmpty() && (a.contains(b) || b.contains(a));
    }

    private static boolean uniqueIssuer(List<CardAccount> cards, String detected) {
        int count = 0;
        for (CardAccount card : cards) if (sameIssuer(card.issuer, detected)) count++;
        return count == 1;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[\\s().+-]", "").replaceFirst("^82", "0").trim();
    }
}
