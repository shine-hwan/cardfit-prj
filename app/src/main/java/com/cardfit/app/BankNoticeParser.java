package com.cardfit.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses common Korean card approval SMS text. Messages stay on the device. */
public final class BankNoticeParser {
    private static final Pattern WON = Pattern.compile("(?:₩|￦|KRW)\\s*([0-9][0-9,]*)|([0-9][0-9,]*)\\s*(?:원|KRW)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LABELLED_AMOUNT = Pattern.compile("(?:승인\\s*금액|결제\\s*금액|금액)\\s*[:：=]?\\s*([0-9][0-9,]*)");
    private static final Pattern USD = Pattern.compile("(?:US\\$|USD|\\$)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)|([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*(?:USD|US\\$|달러)", Pattern.CASE_INSENSITIVE);
    private static final Pattern INSTALLMENT = Pattern.compile("(\\d{1,2})\\s*개월|할부\\s*(\\d{1,2})\\s*(?:개월)?");
    private static final Pattern MASKED_LAST4 = Pattern.compile("(?:[*＊]{2,}|[xXＸ]{2,}|끝\\s*)(\\d{4})");
    private static final Pattern DATE_LIKE = Pattern.compile("\\d{1,2}[./월-]\\s*\\d{1,2}");
    private static final Pattern SPACE = Pattern.compile("\\s+");

    private BankNoticeParser() {}

    /** Broad gate shared by monthly inbox import and live message-notification capture. */
    public static boolean isCardApprovalOrCancellation(String sender, String body) {
        String raw = ((sender == null ? "" : sender) + " " + (body == null ? "" : body)).toLowerCase(Locale.KOREA);
        String compact = raw.replaceAll("\\s+", "");
        boolean approvalLike = compact.contains("승인") || compact.contains("취소") || raw.contains("authorization")
                || raw.contains("approved") || raw.contains("cancellation") || raw.contains("cancelled") || raw.contains("reversal");
        if (!approvalLike) return false;
        if (compact.contains("인증번호") || compact.contains("일회용") || raw.contains("otp") || compact.contains("입금")
                || compact.contains("출금") || compact.contains("이체") || compact.contains("결제대금")
                || compact.contains("결제예정") || compact.contains("청구안내") || compact.contains("승인거절")
                || compact.contains("승인실패") || compact.contains("승인불가")) return false;
        boolean cardIssuer = !issuer(raw).isEmpty();
        boolean cardMarker = compact.contains("카드") || compact.contains("일시불") || compact.contains("할부") || cardIssuer;
        boolean currencyMarker = compact.contains("원") || compact.contains("krw") || compact.contains("₩") || compact.contains("￦")
                || compact.contains("usd") || compact.contains("us$") || compact.contains("$") || compact.contains("달러");
        return cardMarker || currencyMarker;
    }

    public static LedgerTransaction parse(String packageName, String title, String body, long when) {
        String raw = ((title == null ? "" : title) + " " + (body == null ? "" : body)).trim();
        if (raw.isEmpty()) return null;
        String lower = raw.toLowerCase(Locale.KOREA);
        if (!(lower.contains("승인") || lower.contains("결제") || lower.contains("이용") || lower.contains("사용") || lower.contains("취소")
                || lower.contains("authorization") || lower.contains("approved") || lower.contains("purchase"))) return null;
        if (lower.contains("인증번호") || lower.contains("일회용") || lower.contains("otp") || lower.contains("입금") || lower.contains("출금")
                || lower.contains("결제대금") || lower.contains("결제예정") || lower.contains("결제 예정") || lower.contains("결제일")
                || lower.contains("청구") || lower.contains("이용안내") || lower.contains("이용금액") || lower.contains("이번달") || lower.contains("이번 달")) return null;
        Matcher moneyMatcher = WON.matcher(raw);
        Matcher usdMatcher = USD.matcher(raw); boolean hasWon = moneyMatcher.find(); boolean hasUsd = usdMatcher.find();
        String number;
        if (hasWon) number = moneyMatcher.group(1) != null ? moneyMatcher.group(1) : moneyMatcher.group(2);
        else if (hasUsd) number = usdMatcher.group(1) != null ? usdMatcher.group(1) : usdMatcher.group(2);
        else {
            Matcher labelled = LABELLED_AMOUNT.matcher(raw);
            if (!labelled.find()) return null;
            number = labelled.group(1); moneyMatcher = labelled;
        }
        long amount = 0; double foreignAmount = 0;
        try {
            if (hasWon || !hasUsd) amount = Long.parseLong(number.replace(",", ""));
            else foreignAmount = Double.parseDouble(number.replace(",", ""));
        } catch (Exception e) { return null; }
        if (amount <= 0 && foreignAmount <= 0) return null;
        boolean cancelled = lower.contains("취소") || lower.contains("승인취소") || lower.contains("cancel") || lower.contains("reversal");

        int months = 1;
        Matcher im = INSTALLMENT.matcher(raw);
        if (im.find()) {
            String count = im.group(1) != null ? im.group(1) : im.group(2);
            try { months = Math.max(1, Math.min(60, Integer.parseInt(count))); } catch (Exception ignored) {}
        }

        LedgerTransaction t = new LedgerTransaction();
        t.kind = LedgerTransaction.EXPENSE; t.amount = cancelled ? -amount : amount; t.installmentMonths = cancelled ? 1 : months;
        if (hasUsd) { t.foreignCurrency = "USD"; t.foreignAmount = (cancelled ? -1 : 1) * Double.parseDouble((usdMatcher.group(1) != null ? usdMatcher.group(1) : usdMatcher.group(2)).replace(",", "")); }
        t.dateMillis = when > 0 ? when : System.currentTimeMillis(); t.source = "문자 자동"; t.memo = "문자 승인 자동 등록";
        Matcher selectedAmount = hasWon ? moneyMatcher : (hasUsd ? usdMatcher : moneyMatcher);
        t.merchant = merchantFrom(raw, selectedAmount.start(), selectedAmount.end());
        t.fingerprint = fingerprint(packageName, title, body, t.dateMillis);
        return t;
    }

    /** History import accepts less uniform bank copy, but still requires an explicit approval/cancellation and amount. */
    public static LedgerTransaction parseHistory(String sender, String body, long when) {
        return parseHistory(sender, body, when, false);
    }

    public static LedgerTransaction parseHistory(String sender, String body, long when, boolean configuredSender) {
        LedgerTransaction parsed = parse("sms-history", sender, body, when);
        if (parsed != null) return parsed;
        String raw = ((sender == null ? "" : sender) + " " + (body == null ? "" : body)).trim();
        String lower = raw.toLowerCase(Locale.KOREA);
        boolean approvalMarker = lower.contains("승인") || lower.contains("취소") || lower.contains("authorization") || lower.contains("approved") || lower.contains("purchase");
        boolean cardFormat = lower.contains("일시불") || lower.contains("할부") || lower.contains("해외") || USD.matcher(raw).find();
        if (!approvalMarker && !(configuredSender && cardFormat)) return null;
        if (lower.contains("인증번호") || lower.contains("일회용") || lower.contains("otp") || lower.contains("입금") || lower.contains("출금")
                || lower.contains("결제대금") || lower.contains("결제예정") || lower.contains("결제 예정") || lower.contains("청구")) return null;
        Matcher amountMatcher = WON.matcher(raw); String number;
        Matcher usdMatcher = USD.matcher(raw); boolean hasWon = amountMatcher.find(); boolean hasUsd = usdMatcher.find();
        if (hasWon) number = amountMatcher.group(1) != null ? amountMatcher.group(1) : amountMatcher.group(2);
        else if (hasUsd) number = usdMatcher.group(1) != null ? usdMatcher.group(1) : usdMatcher.group(2);
        else {
            Matcher labelled = LABELLED_AMOUNT.matcher(raw); if (!labelled.find()) return null;
            number = labelled.group(1); amountMatcher = labelled;
        }
        long amount = 0; double foreignAmount = 0;
        try { if (hasWon || !hasUsd) amount = Long.parseLong(number.replace(",", "")); else foreignAmount = Double.parseDouble(number.replace(",", "")); }
        catch (Exception e) { return null; }
        if (amount <= 0 && foreignAmount <= 0) return null;
        boolean cancelled = lower.contains("취소") || lower.contains("cancel") || lower.contains("reversal"); int months = 1;
        Matcher im = INSTALLMENT.matcher(raw);
        if (im.find() && !cancelled) try { months = Math.max(1, Math.min(60, Integer.parseInt(im.group(1) != null ? im.group(1) : im.group(2)))); } catch (Exception ignored) {}
        LedgerTransaction transaction = new LedgerTransaction(); transaction.kind = LedgerTransaction.EXPENSE;
        transaction.amount = cancelled ? -amount : amount; transaction.installmentMonths = cancelled ? 1 : months;
        if (hasUsd) { transaction.foreignCurrency = "USD"; transaction.foreignAmount = (cancelled ? -1 : 1) * Double.parseDouble((usdMatcher.group(1) != null ? usdMatcher.group(1) : usdMatcher.group(2)).replace(",", "")); }
        transaction.dateMillis = when > 0 ? when : System.currentTimeMillis(); transaction.source = "문자 내역 가져오기";
        transaction.memo = "문자 승인 자동 등록"; Matcher selectedAmount = hasWon ? amountMatcher : (hasUsd ? usdMatcher : amountMatcher);
        transaction.merchant = merchantFrom(raw, selectedAmount.start(), selectedAmount.end());
        transaction.fingerprint = fingerprint("sms-history", sender, body, transaction.dateMillis); return transaction;
    }

    public static String lastFour(String raw) {
        Matcher m = MASKED_LAST4.matcher(raw == null ? "" : raw);
        return m.find() ? m.group(1) : "";
    }

    public static String issuer(String text) {
        String s = text == null ? "" : text;
        String[][] banks = {{"KB국민", "KB국민"}, {"국민", "국민"}, {"신한", "신한"}, {"현대", "현대"}, {"삼성", "삼성"},
                {"롯데", "롯데"}, {"우리", "우리"}, {"하나", "하나"}, {"NH농협", "농협"}, {"농협", "농협"}, {"BC", "BC"}, {"비씨", "BC"}, {"카카오뱅크", "카카오뱅크"}};
        for (String[] bank : banks) if (s.toLowerCase(Locale.KOREA).contains(bank[0].toLowerCase(Locale.KOREA))) return bank[1];
        return "";
    }

    private static String merchantFrom(String raw, int start, int end) {
        String after = raw.substring(end);
        Matcher date = DATE_LIKE.matcher(after);
        if (date.find()) {
            after = after.substring(date.end()).replaceFirst("^\\s*\\d{1,2}:\\d{2}\\s*", " ");
        }
        String candidate = after.replaceAll("승인취소|승인|취소|authorization|approved|purchase|일시불|할부|해외|국내|누적|이용|결제|원|USD|US\\$|\\$", " ")
                .replaceAll("[0-9][0-9,]*", " ").trim();
        candidate = SPACE.matcher(candidate).replaceAll(" ").replaceAll("^[·:/| -]+|[·:/| -]+$", "").trim();
        if (!candidate.isEmpty() && candidate.length() <= 40) return candidate;
        String before = raw.substring(0, start).replaceAll("승인취소|승인|취소|일시불|할부|해외|국내|누적|이용|결제|원", " ")
                .replaceAll("[*＊xXＸ]{2,}\\s*\\d{0,4}", " ").replaceAll("[0-9][0-9,]*", " ").trim();
        String[] tokens = SPACE.matcher(before).replaceAll(" ").split(" ");
        for (int i = tokens.length - 1; i >= 0; i--) {
            String token = tokens[i].replaceAll("[^가-힣a-zA-Z0-9&._-]", "");
            if (token.length() >= 2 && !token.matches(".*(?:님|씨)$")) return token;
        }
        return "카드 결제";
    }

    private static String fingerprint(String pkg, String title, String body, long when) {
        try {
            String value = String.valueOf(pkg) + "|" + String.valueOf(title) + "|" + String.valueOf(body) + "|" + when;
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(); for (byte b : bytes) out.append(String.format(Locale.US, "%02x", b)); return out.toString();
        } catch (Exception e) { return String.valueOf(pkg) + "|" + when; }
    }
}
