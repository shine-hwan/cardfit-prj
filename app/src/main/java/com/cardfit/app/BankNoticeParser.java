package com.cardfit.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Calendar;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses common Korean card approval / cancellation SMS text. Messages stay on the device.
 *
 * Typical formats handled:
 *   신한카드(1234)승인 홍*동 12,000원(일시불)06/15 14:30 스타벅스 누적1,234,567원
 *   KB국민카드1*2*승인 홍*동님 15,000원 일시불 06/15 14:30 GS25 누적500,000원
 *   삼성1234승인 홍*동 45,000원 03개월 06/15 14:30 쿠팡
 *   [Web발신] 현대카드 M 승인 홍*동 USD 12.99 06/15 14:30 NETFLIX.COM 누적 312,000원
 */
public final class BankNoticeParser {
    private static final Pattern WON = Pattern.compile(
            "(?:₩|￦|KRW)\\s*[-−]?\\s*([0-9][0-9,]*)|([0-9][0-9,]*)\\s*(?:원(?!화)|KRW)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LABELLED_AMOUNT = Pattern.compile("(?:승인\\s*금액|결제\\s*금액|이용\\s*금액|금액)\\s*[:：=]?\\s*([0-9][0-9,]*)");
    private static final Pattern USD = Pattern.compile(
            "(?:US\\$|USD|\\$)\\s*[-−]?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)|([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*(?:USD|US\\$|달러)", Pattern.CASE_INSENSITIVE);
    private static final Pattern INSTALLMENT = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*개월|할부\\s*\\(?\\s*(\\d{1,2})(?!\\d)");
    private static final Pattern MASKED_LAST4 = Pattern.compile("(?:[*＊]{2,}|[xXＸ]{2,}|끝\\s*자리?\\s*|\\()\\s*(\\d{4})(?!\\d)");
    private static final Pattern MONTH_DAY_TIME = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*[/.\\-월]\\s*(\\d{1,2})\\s*일?\\s+(\\d{1,2}):(\\d{2})(?!\\d)");
    private static final Pattern TIME = Pattern.compile("(?<!\\d)\\d{1,2}:\\d{2}(?::\\d{2})?(?!\\d)");
    private static final Pattern DATE_LIKE = Pattern.compile("(?<!\\d)\\d{1,2}\\s*[/.\\-월]\\s*\\d{1,2}\\s*일?(?!\\d)");
    /**
     * Any "취소" (승인취소, 매입취소, 부분취소, 취소되었습니다, 결제가 취소, standalone 취소 ...) except guidance text
     * such as "취소 시", "취소하시려면", "취소 가능", "취소 문의", "취소수수료".
     */
    private static final Pattern STANDALONE_CANCEL = Pattern.compile(
            "취소(?!\\s*(?:시(?![작])|하시|하실|하려|하고|요청|방법|가능|불가|문의|규정|수수료|기한|신청|및|또는|안내\\s*드))");
    /** A minus sign by the amount ("-10,000원", "KRW-39,990", "USD-12.99") also marks a cancellation/refund. */
    private static final Pattern NEGATIVE_AMOUNT = Pattern.compile(
            "(?<![0-9A-Za-z])[-−]\\s*(?:₩|￦|KRW|USD|US\\$|\\$)?\\s*[0-9]|(?:₩|￦|KRW|USD|US\\$|\\$)\\s*[-−]\\s*[0-9]", Pattern.CASE_INSENSITIVE);
    /** Words that, right before an amount, mean the number is a running total or limit rather than this purchase. */
    private static final Pattern NON_PURCHASE_PREFIX = Pattern.compile("(?:누적|잔여|잔액|한도|합계|총액|총|가능|포인트|적립|할인|캐시백|결제예정|청구)\\s*(?:금액|액)?\\s*[:：]?\\s*$");
    private static final Pattern SPACE = Pattern.compile("[ \\t\\u00A0\\u3000]+");

    private BankNoticeParser() {}

    // ------------------------------------------------------------------ gates

    /** Gate for live notification capture: must look like a card approval or cancellation. */
    public static boolean isCardApprovalOrCancellation(String sender, String body) {
        String raw = normalize(join(sender, body)).toLowerCase(Locale.KOREA);
        String compact = raw.replaceAll("\\s+", "");
        if (hardReject(compact, raw)) return false;
        boolean approvalLike = approvalWord(compact, raw);
        boolean cardMarker = compact.contains("카드") || compact.contains("체크") || compact.contains("일시불")
                || compact.contains("할부") || !issuer(raw).isEmpty();
        boolean currencyMarker = WON.matcher(raw).find() || USD.matcher(raw).find();
        if (!approvalLike) {
            // Plain-text notices without "승인", e.g. "KB국민체크(1*2*) 홍*동님 12/12 14:30 10,000원 GS25 사용":
            // a card marker, a won/USD amount and a use word together count as a card payment.
            boolean useWord = compact.contains("사용") || compact.contains("결제") || compact.contains("이용") || compact.contains("구매");
            boolean strongCard = compact.contains("카드") || compact.contains("체크") || !issuer(raw).isEmpty();
            return strongCard && currencyMarker && useWord && !softReject(compact);
        }
        if (softReject(compact)) return false;
        return cardMarker || currencyMarker;
    }

    /**
     * Auto-registration rule for 문자 · 카톡 · 앱 알림: a Korean card company name anywhere ("삼성", "삼성카드",
     * "롯데", "KB국민" …), the word 승인 / 승인취소 / 취소, and a won or dollar amount. Only one-time codes and
     * declined approvals are excluded. The user confirms or deletes the result in the 확인 list.
     */
    public static boolean isSimpleCardNotice(String sender, String body) {
        String raw = normalize(join(sender, body)).toLowerCase(Locale.KOREA);
        String compact = raw.replaceAll("\\s+", "");
        if (hardReject(compact, raw)) return false;
        if (issuer(raw).isEmpty()) return false;
        if (!compact.contains("승인") && !compact.contains("취소")) return false;
        return WON.matcher(raw).find() || USD.matcher(raw).find();
    }

    /** Monthly inbox import: approval/cancellation-like messages are listed first for user review. */
    public static boolean isMonthlyCardApprovalCandidate(String sender, String body) {
        String raw = normalize(join(sender, body)).toLowerCase(Locale.KOREA);
        String compact = raw.replaceAll("\\s+", "");
        if (hardReject(compact, raw)) return false;
        return approvalWord(compact, raw) && !softReject(compact);
    }

    // ------------------------------------------------------------------ parse

    /** Strict parse used for live notifications and shared text. Returns null when no card purchase amount is found. */
    public static LedgerTransaction parse(String packageName, String title, String body, long when) {
        LedgerTransaction t = parseCore(title, body, when, false);
        if (t != null) t.source = "문자 자동";
        return t;
    }

    /** History import accepts less uniform copy, but still requires a card marker and an amount. */
    public static LedgerTransaction parseHistory(String sender, String body, long when) {
        return parseHistory(sender, body, when, false);
    }

    public static LedgerTransaction parseHistory(String sender, String body, long when, boolean configuredSender) {
        LedgerTransaction t = parseCore(sender, body, when, configuredSender);
        if (t != null) t.source = "문자 내역 가져오기";
        return t;
    }

    private static LedgerTransaction parseCore(String title, String body, long when, boolean lenient) {
        String raw = normalize(join(title, body));
        if (raw.isEmpty()) return null;
        String lower = raw.toLowerCase(Locale.KOREA);
        String compact = lower.replaceAll("\\s+", "");
        if (hardReject(compact, lower)) return null;

        boolean approval = approvalWord(compact, lower)
                || ((compact.contains("승인") || compact.contains("취소")) && !issuer(lower).isEmpty());
        boolean cardMarker = compact.contains("카드") || compact.contains("체크") || !issuer(lower).isEmpty();
        boolean useWord = compact.contains("결제") || compact.contains("사용") || compact.contains("이용");
        boolean foreignFormat = compact.contains("해외") || USD.matcher(raw).find();
        if (!approval && !(cardMarker && useWord) && !(lenient && (cardMarker || foreignFormat))) return null;
        if (!approval && softReject(compact)) return null;
        if (approval && billingNotice(compact)) return null;

        Matcher won = firstPurchaseAmount(WON, raw);
        Matcher usd = firstPurchaseAmount(USD, raw);
        Matcher labelled = null;
        if (won == null && usd == null) {
            labelled = LABELLED_AMOUNT.matcher(raw);
            if (!labelled.find()) return null;
        }

        long amount = 0; double foreignAmount = 0;
        Matcher selected;
        try {
            if (won != null) { amount = Long.parseLong(group(won).replace(",", "")); selected = won; }
            else if (usd != null) { foreignAmount = Double.parseDouble(group(usd).replace(",", "")); selected = usd; }
            else { amount = Long.parseLong(labelled.group(1).replace(",", "")); selected = labelled; }
            if (usd != null && foreignAmount == 0) foreignAmount = Double.parseDouble(group(usd).replace(",", ""));
        } catch (Exception e) { return null; }
        if (amount <= 0 && foreignAmount <= 0) return null;
        if (amount > 100_000_000L) return null; // Not a single card approval; probably an account number or total.

        boolean cancelled = STANDALONE_CANCEL.matcher(raw).find() || NEGATIVE_AMOUNT.matcher(raw).find()
                || compact.contains("취소되") || compact.contains("취소완료")
                || lower.contains("cancel") || lower.contains("reversal");

        int months = 1;
        if (!cancelled && !compact.contains("일시불")) {
            Matcher im = INSTALLMENT.matcher(raw);
            if (im.find()) {
                String count = im.group(1) != null ? im.group(1) : im.group(2);
                try { months = Math.max(1, Math.min(60, Integer.parseInt(count))); } catch (Exception ignored) {}
            }
        }

        LedgerTransaction t = new LedgerTransaction();
        t.kind = LedgerTransaction.EXPENSE;
        t.amount = cancelled ? -amount : amount;
        t.installmentMonths = cancelled ? 1 : months;
        if (usd != null && foreignAmount > 0) { t.foreignCurrency = "USD"; t.foreignAmount = (cancelled ? -1 : 1) * foreignAmount; }
        long base = when > 0 ? when : System.currentTimeMillis();
        t.dateMillis = dateFromBody(raw, base);
        t.memo = "문자 승인 자동 등록";
        t.merchant = merchantFrom(raw, selected.start(), selected.end());
        if (cancelled && "카드 결제".equals(t.merchant)) t.merchant = "카드 취소";
        t.fingerprint = contentFingerprint(t, lastFour(raw));
        return t;
    }

    // ------------------------------------------------------------------ helpers (public)

    public static String lastFour(String raw) {
        Matcher m = MASKED_LAST4.matcher(raw == null ? "" : raw);
        return m.find() ? m.group(1) : "";
    }

    public static String issuer(String text) {
        String s = text == null ? "" : text.toLowerCase(Locale.KOREA);
        int[] hit = issuerHit(s, BANKS);
        return hit[0] < 0 ? "" : BANKS[hit[1]][1];
    }

    private static final String[][] BANKS = {
            {"kb국민", "KB국민"}, {"국민카드", "KB국민"}, {"[kb]", "KB국민"}, {"kb카드", "KB국민"}, {"국민", "KB국민"},
            {"신한", "신한"}, {"현대카드", "현대"}, {"현대", "현대"}, {"삼성", "삼성"}, {"롯데", "롯데"},
            {"우리카드", "우리"}, {"우리(", "우리"}, {"우리", "우리"}, {"하나카드", "하나"}, {"하나(", "하나"}, {"하나", "하나"},
            {"nh농협", "농협"}, {"농협", "농협"}, {"nh카드", "농협"}, {"nh", "농협"},
            {"bc카드", "BC"}, {"비씨", "BC"}, {"bc(", "BC"}, {"[bc]", "BC"},
            {"카카오뱅크", "카카오뱅크"}, {"카뱅", "카카오뱅크"}, {"케이뱅크", "케이뱅크"}, {"토스뱅크", "토스뱅크"}, {"토스", "토스뱅크"},
            {"씨티", "씨티"}, {"citi", "씨티"}, {"ibk", "IBK기업"}, {"기업", "IBK기업"}, {"sc제일", "SC제일"},
            {"수협", "수협"}, {"광주", "광주"}, {"전북", "전북"}, {"jb", "전북"}, {"bnk", "BNK"}, {"부산", "BNK"}, {"경남", "BNK"},
            {"dgb", "iM"}, {"대구", "iM"}, {"im뱅크", "iM"}, {"제주", "제주"}, {"신협", "신협"}, {"새마을", "새마을"},
            {"mg체크", "새마을"}, {"우체국", "우체국"}};

    /** {index of the earliest issuer keyword in s (-1 if none), row in banks}. The card brand is printed first,
     *  so the earliest hit wins and a merchant such as "현대백화점" later in the text does not override it. */
    private static int[] issuerHit(String s, String[][] banks) {
        int bestIndex = Integer.MAX_VALUE, bestLength = 0, bestRow = -1;
        for (int row = 0; row < banks.length; row++) {
            String key = banks[row][0];
            int index = s.indexOf(key);
            if (index < 0) continue;
            if (key.equals("nh") && !s.matches("(?s).*(?<![a-z])nh(?![a-z]).*")) continue;
            if (index < bestIndex || (index == bestIndex && key.length() > bestLength)) {
                bestIndex = index; bestLength = key.length(); bestRow = row;
            }
        }
        return new int[]{bestRow < 0 ? -1 : bestIndex, bestRow};
    }

    /**
     * True when the given issuer is the card company the message is about: its name comes within the first
     * 60 characters, or anywhere before the first amount (long LMS notices often start with a long header).
     * A merchant name after the amount, such as "현대백화점", does not count.
     */
    public static boolean issuerNearStart(String text, String issuerName) {
        if (issuerName == null || issuerName.isEmpty()) return false;
        String s = normalize(text).toLowerCase(Locale.KOREA);
        int[] hit = issuerHit(s, BANKS);
        if (hit[0] < 0 || !issuerName.equalsIgnoreCase(BANKS[hit[1]][1])) return false;
        if (hit[0] < 60) return true;
        Matcher won = WON.matcher(s), usd = USD.matcher(s);
        int firstAmount = Integer.MAX_VALUE;
        if (won.find()) firstAmount = won.start();
        if (usd.find()) firstAmount = Math.min(firstAmount, usd.start());
        return hit[0] < firstAmount;
    }

    /** Short explanation of what the matcher sees in a message, for the import diagnostics screen. */
    public static String explain(String text) {
        String s = normalize(text).toLowerCase(Locale.KOREA);
        int[] hit = issuerHit(s, BANKS);
        String issuerPart = hit[0] < 0 ? "카드사 이름 없음" : "카드사 " + BANKS[hit[1]][1] + " (" + (hit[0] + 1) + "번째 글자)";
        java.util.LinkedHashSet<String> groups = new java.util.LinkedHashSet<>();
        Matcher g = Pattern.compile("(?<![0-9*＊xX])([0-9*＊xX]{4})(?![0-9*＊xX])").matcher(normalize(text));
        while (g.find() && groups.size() < 6) {
            String v = g.group(1); int digits = v.replaceAll("\\D", "").length();
            if (digits >= 2 && !v.matches("[xX]+")) groups.add(v);
        }
        return issuerPart + " · 4자리 후보 " + (groups.isEmpty() ? "없음" : String.join(", ", groups));
    }

    // ------------------------------------------------------------------ helpers (private)

    private static String join(String a, String b) {
        return ((a == null ? "" : a) + "\n" + (b == null ? "" : b)).trim();
    }

    /** Removes carrier prefixes and normalizes full-width characters that break the regexes. */
    private static String normalize(String text) {
        if (text == null) return "";
        StringBuilder out = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (c >= '０' && c <= '９') out.append((char) ('0' + (c - '０')));
            else if (c == '，') out.append(',');
            else if (c == '：') out.append(':');
            else if (c == '／') out.append('/');
            else if (c == '\r') out.append('\n');
            else out.append(c);
        }
        return out.toString().replaceAll("\\[\\s*(?:Web|WEB|web)\\s*발신\\s*\\]", " ")
                .replaceAll("\\(\\s*광고\\s*\\)", " ").trim();
    }

    private static boolean approvalWord(String compact, String lower) {
        return compact.contains("승인") || STANDALONE_CANCEL.matcher(lower).find() || compact.contains("일시불")
                || compact.matches(".*할부\\(?\\d{1,2}.*") || compact.matches(".*\\d{1,2}개월.*(?:카드|승인).*")
                || lower.contains("authorization") || lower.contains("approved") || lower.contains("purchase")
                || lower.contains("cancellation") || lower.contains("cancelled") || lower.contains("reversal");
    }

    /** Never a card purchase, whatever else the text says. */
    private static boolean hardReject(String compact, String lower) {
        return compact.contains("인증번호") || compact.contains("일회용") || compact.contains("본인확인번호")
                || Pattern.compile("(?<![a-z])otp(?![a-z])").matcher(lower).find()
                || compact.contains("승인거절") || compact.contains("승인실패") || compact.contains("승인불가")
                || compact.contains("거절되었") || compact.contains("승인이거절");
    }

    /** Bank/account notices that only count when no approval wording is present. */
    private static boolean softReject(String compact) {
        return compact.contains("입금") || compact.contains("출금") || compact.contains("이체") || billingNotice(compact)
                || compact.contains("이용안내") || compact.contains("이번달") || compact.contains("결제일");
    }

    private static boolean billingNotice(String compact) {
        return compact.contains("결제대금") || compact.contains("결제예정") || compact.contains("청구금액")
                || compact.contains("청구안내") || compact.contains("명세서");
    }

    private static String group(Matcher m) { return m.group(1) != null ? m.group(1) : m.group(2); }

    /** First amount that isn't a running total, remaining limit or points figure. */
    private static Matcher firstPurchaseAmount(Pattern pattern, String raw) {
        Matcher m = pattern.matcher(raw);
        while (m.find()) {
            String before = raw.substring(Math.max(0, m.start() - 10), m.start());
            if (NON_PURCHASE_PREFIX.matcher(before).find()) continue;
            String number = group(m);
            if (number == null || number.replace(",", "").isEmpty()) continue;
            return m;
        }
        return null;
    }

    /** Uses the approval date/time printed in the message (MM/DD HH:mm) when it is plausible. */
    private static long dateFromBody(String raw, long base) {
        Matcher m = MONTH_DAY_TIME.matcher(raw);
        if (!m.find()) return base;
        try {
            int month = Integer.parseInt(m.group(1)), day = Integer.parseInt(m.group(2));
            int hour = Integer.parseInt(m.group(3)), minute = Integer.parseInt(m.group(4));
            if (month < 1 || month > 12 || day < 1 || day > 31 || hour > 23 || minute > 59) return base;
            Calendar ref = Calendar.getInstance(); ref.setTimeInMillis(base);
            Calendar c = Calendar.getInstance(); c.clear();
            c.set(ref.get(Calendar.YEAR), month - 1, day, hour, minute, 0);
            // A December message received in January belongs to the previous year.
            if (c.getTimeInMillis() > base + 36L * 60 * 60 * 1000) c.add(Calendar.YEAR, -1);
            long diff = base - c.getTimeInMillis();
            if (diff < -36L * 60 * 60 * 1000 || diff > 400L * 24 * 60 * 60 * 1000) return base;
            return c.getTimeInMillis();
        } catch (Exception e) { return base; }
    }

    private static final String NOISE = "승인\\s*취소|승인|취소|authorization|approved|purchase|일시불|할부|\\d{1,2}\\s*개월|해외|국내|체크|신용|"
            + "누적|이용|결제|사용|USD|US\\$|KRW|\\$|원(?![가-힣])";

    /** Field captions in card-style messages; a line holding only one of these is never the merchant. */
    private static final Pattern FIELD_LABEL = Pattern.compile(
            "(?:고객\\s*명?|성명|이름|승인\\s*(?:시각|시간|일시|일자|번호|금액)|거래\\s*(?:일시|일자|시각)|이용\\s*(?:일시|일자|시각|카드|금액)"
            + "|일시|일자|시각|카드\\s*번호|카드|금액|할부\\s*(?:개월)?|결제\\s*방법|구분|상태|내역|가맹점\\s*명?|누적\\s*(?:금액)?)");
    /** Layout values that may leak from rich-card JSON (e.g. "6dp"). */
    private static final Pattern STYLE_TOKEN = Pattern.compile(
            "(?i)(?:-?\\d+(?:\\.\\d+)?\\s*(?:dp|dip|sp|px|pt|em|rem)\\s*)+|#[0-9a-f]{3,8}|wrap_content|match_parent");

    private static String merchantFrom(String raw, int start, int end) {
        // 1) Usual layout: amount → (installment) → date time → merchant → 누적...
        String after = raw.substring(end);
        Matcher time = TIME.matcher(after);
        String region = null;
        boolean timeFound = time.find();
        // 0) Card-style layout (KB국민카드 RCS): one value per line — amount, merchant, "고객명", name, "승인시각", time.
        //    When the time is on a later line than the amount, the merchant is the first real line in between.
        int nl = after.indexOf('\n');
        if (timeFound && nl >= 0) {
            int stop = time.start();
            if (nl < stop) {
                String[] between = after.substring(nl + 1, stop).split("\n");
                for (String line : between) {
                    String c = cleanMerchant(line);
                    if (!c.isEmpty() && issuer(c).isEmpty()) return c;
                }
            }
        }
        if (timeFound && time.start() <= 40) region = after.substring(time.end());
        else {
            Matcher date = DATE_LIKE.matcher(after);
            if (date.find() && date.start() <= 40) region = after.substring(date.end());
        }
        String candidate = cleanMerchant(region == null ? after : region);
        if (!candidate.isEmpty()) return candidate;

        // 2) Merchant printed before the amount: take text after the last time stamp, else the last line.
        String before = raw.substring(0, start);
        Matcher t2 = TIME.matcher(before); int lastTimeEnd = -1;
        while (t2.find()) lastTimeEnd = t2.end();
        String segment = lastTimeEnd >= 0 ? before.substring(lastTimeEnd) : before;
        String[] lines = segment.split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String c = cleanMerchant(lines[i]);
            if (!c.isEmpty() && issuer(c).isEmpty()) return c;
        }
        return "카드 결제";
    }

    private static String cleanMerchant(String text) {
        if (text == null) return "";
        String s = text.replaceFirst("^[\\s\\n]+", "");
        // Merchant is the first non-empty line, up to running-total / limit / ad markers.
        int nl = s.indexOf('\n'); if (nl >= 0) s = s.substring(0, nl);
        s = s.split("(?:총\\s*누적|누적|잔여|잔액|한도|사용\\s*가능|총\\s*이용|▶|※|☞|http|www\\.|\\[)", 2)[0];
        // Corporate markers "(주)", "㈜", "(유)" would lose their "(" in the trim below ("주)제이에이치대"); drop them.
        s = s.replaceAll("[(（]\\s*(?:주|유|사|재)\\s*[)）]|[㈜㈲]", " ");
        // Masked customer names such as "홍*동" or "홍*동님" are never the merchant.
        s = s.replaceAll("(?<![가-힣])[가-힣]{1,2}[*＊][가-힣]{0,2}(?:님|씨)?(?![가-힣])", " ");
        s = s.replaceAll(NOISE, " ")
                .replaceAll("\\(\\s*\\)", " ")
                .replaceAll("(?<![A-Za-z가-힣0-9])[0-9][0-9,]*(?:\\.[0-9]+)?\\s*원?(?![A-Za-z가-힣0-9])", " ")
                .replaceAll("[*＊]{1,}", " ");
        s = SPACE.matcher(s).replaceAll(" ").replaceAll("^[·:/|()\\-, ]+|[·:/|()\\-, ]+$", "").trim();
        // "가맹점명: 스마일약국" → "스마일약국"
        s = s.replaceFirst("^(?:이용\\s*)?가맹점\\s*명?\\s*[:：]?\\s*", "").trim();
        if (FIELD_LABEL.matcher(s).matches()) return "";
        if (STYLE_TOKEN.matcher(s).matches()) return "";
        if (s.matches(".*(?:님|씨)$")) return "";
        if (s.length() < 2 || s.length() > 40) return "";
        if (!s.matches(".*[가-힣A-Za-z].*")) return "";
        return s;
    }

    /** Same purchase → same key, whether it arrived by notification, monthly import or share. */
    private static String contentFingerprint(LedgerTransaction t, String four) {
        long minute = t.dateMillis / 60_000L;
        String value = "v2|" + t.amount + "|" + t.foreignAmount + "|" + four + "|" + minute;
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(); for (byte b : bytes) out.append(String.format(Locale.US, "%02x", b)); return out.toString();
        } catch (Exception e) { return value; }
    }
}
