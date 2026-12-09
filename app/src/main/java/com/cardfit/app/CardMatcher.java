package com.cardfit.app;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Assigns a card only when multiple SMS details support the same match. */
public final class CardMatcher {
    private CardMatcher() {}

    public static CardAccount match(List<CardAccount> cards, String sender, String content) {
        return match(cards, sender, content, true);
    }

    public static CardAccount match(List<CardAccount> cards, String sender, String content, boolean allowSingleCardFallback) {
        String text = (sender == null ? "" : sender) + " " + (content == null ? "" : content);
        String compactText = text.toLowerCase(Locale.KOREA).replaceAll("\\s+", "");
        String normalizedSender = normalize(sender);
        String senderDigits = normalizedSender.replaceAll("\\D", "");
        CardAccount best = null; int bestScore = 0; boolean tied = false;
        for (CardAccount card : cards) {
            int score = 0;
            String four = card.lastFour == null ? "" : card.lastFour.replaceAll("\\D", "");
            if (four.length() == 4 && Pattern.compile("(?<!\\d)" + Pattern.quote(four) + "(?!\\d)").matcher(text).find()) score += 4;
            String configuredSender = normalize(card.smsSender);
            if (!configuredSender.isEmpty()) {
                String configuredDigits = configuredSender.replaceAll("\\D", "");
                boolean senderMatches = configuredSender.equals(normalizedSender)
                        || (configuredDigits.length() >= 7 && senderDigits.length() >= 7
                        && (configuredDigits.endsWith(senderDigits) || senderDigits.endsWith(configuredDigits)));
                if (senderMatches) score += 5;
            }
            String issuer = card.issuer == null ? "" : card.issuer.toLowerCase(Locale.KOREA).replaceAll("\\s+", "");
            if (issuer.endsWith("카드")) issuer = issuer.substring(0, issuer.length() - 2);
            String detectedIssuer = BankNoticeParser.issuer(text).toLowerCase(Locale.KOREA).replaceAll("\\s+", "");
            boolean issuerMatches = !issuer.isEmpty() && compactText.contains(issuer);
            if (!issuerMatches && !issuer.isEmpty() && !detectedIssuer.isEmpty())
                issuerMatches = issuer.contains(detectedIssuer) || detectedIssuer.contains(issuer);
            if (issuerMatches) score += 3;
            if (score >= 5 && score > bestScore) { best = card; bestScore = score; tied = false; }
            else if (score >= 5 && score == bestScore) tied = true;
        }
        if (!tied && best != null) return best;
        return allowSingleCardFallback && cards.size() == 1 ? cards.get(0) : null;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[\\s().-]", "").trim();
    }
}
