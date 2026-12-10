package com.cardfit.app;

import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Usage periods per card. A card's period starts on {@code periodStartDay} and runs to the day before
 * that date next month (start day 1 → the 1st to the last day of the month). A period is billed on
 * {@code paymentDay} of the month after the period ends:
 *   start 1  : 12.1 – 12.31  → paid in January
 *   start 14 : 11.14 – 12.13 → paid in January
 * A start day past the month's last day (e.g. 31 in February) falls on that month's last day.
 */
public final class CardMath {
    private CardMath() {}
    public static String won(long amount) { return NumberFormat.getNumberInstance(Locale.KOREA).format(amount) + "원"; }

    static int startDay(CardAccount card) {
        int d = card == null ? 1 : card.periodStartDay;
        return Math.max(1, Math.min(31, d));
    }

    /** Months between a period's start month and its payment month. */
    private static int paymentLag(CardAccount card) { return startDay(card) == 1 ? 1 : 2; }

    private static int effectiveStart(Calendar month, CardAccount card) {
        return Math.min(startDay(card), month.getActualMaximum(Calendar.DAY_OF_MONTH));
    }

    /** First day (00:00) of the month in which the usage period containing {@code millis} starts. */
    static Calendar periodStartMonth(long millis, CardAccount card) {
        Calendar day = Calendar.getInstance(); day.setTimeInMillis(millis);
        Calendar month = (Calendar) day.clone(); zeroTime(month); month.set(Calendar.DAY_OF_MONTH, 1);
        if (day.get(Calendar.DAY_OF_MONTH) < effectiveStart(month, card)) month.add(Calendar.MONTH, -1);
        return month;
    }

    /** Payment month of the usage period that contains now (the current period). */
    public static Calendar paymentMonthForNow(CardAccount card, long now) {
        return paymentMonthForTransaction(now, card);
    }

    /** Payment month of the usage period that contains the transaction date. */
    public static Calendar paymentMonthForTransaction(long millis, CardAccount card) {
        Calendar month = periodStartMonth(millis, card);
        month.add(Calendar.MONTH, paymentLag(card));
        return month;
    }

    public static Calendar periodStartForPaymentMonth(Calendar paymentMonth, CardAccount card) {
        Calendar start = (Calendar) paymentMonth.clone(); zeroTime(start); start.set(Calendar.DAY_OF_MONTH, 1);
        start.add(Calendar.MONTH, -paymentLag(card));
        start.set(Calendar.DAY_OF_MONTH, effectiveStart(start, card));
        return start;
    }

    public static Calendar periodEndForPaymentMonth(Calendar paymentMonth, CardAccount card) {
        Calendar nextStartMonth = (Calendar) paymentMonth.clone(); zeroTime(nextStartMonth); nextStartMonth.set(Calendar.DAY_OF_MONTH, 1);
        nextStartMonth.add(Calendar.MONTH, -paymentLag(card) + 1);
        nextStartMonth.set(Calendar.DAY_OF_MONTH, effectiveStart(nextStartMonth, card));
        Calendar end = (Calendar) nextStartMonth.clone(); end.add(Calendar.MILLISECOND, -1);
        return end;
    }

    /** Human-readable rule for the card editor, e.g. "전월 14일 ~ 당월 13일" or "매월 1일 ~ 말일". */
    public static String periodRule(int startDay) {
        int s = Math.max(1, Math.min(31, startDay));
        return s == 1 ? "매월 1일 ~ 말일" : "전월 " + s + "일 ~ 당월 " + (s - 1) + "일";
    }

    public static String periodLabel(CardAccount card, long now) {
        Calendar paymentMonth = paymentMonthForNow(card, now);
        Calendar start = periodStartForPaymentMonth(paymentMonth, card), end = periodEndForPaymentMonth(paymentMonth, card);
        SimpleDateFormat f = new SimpleDateFormat("M.d", Locale.KOREA);
        return f.format(start.getTime()) + "–" + f.format(end.getTime());
    }

    public static String paymentDateLabel(CardAccount card, long now) {
        Calendar due = paymentMonthForNow(card, now); due.set(Calendar.DAY_OF_MONTH, Math.min(card.paymentDay, due.getActualMaximum(Calendar.DAY_OF_MONTH)));
        return new SimpleDateFormat("M월 d일", Locale.KOREA).format(due.getTime());
    }

    public static String paymentMonthKey(Calendar month) { return new SimpleDateFormat("yyyy-MM", Locale.US).format(month.getTime()); }
    public static int monthDistance(Calendar from, Calendar to) {
        return (to.get(Calendar.YEAR) - from.get(Calendar.YEAR)) * 12 + to.get(Calendar.MONTH) - from.get(Calendar.MONTH);
    }

    public static long installmentPart(long amount, int months, int part) {
        if (months <= 1 || amount < 0) return amount;
        long base = amount / months, remainder = amount % months;
        return base + (part < remainder ? 1 : 0);
    }

    public static int installmentIndex(CardAccount card, LedgerTransaction t, long referenceMillis) {
        Calendar bought = paymentMonthForTransaction(t.dateMillis, card), current = paymentMonthForNow(card, referenceMillis);
        return monthDistance(bought, current) + 1;
    }

    public static long amountForPaymentMonth(CardAccount card, List<LedgerTransaction> transactions, Calendar targetMonth) {
        long total = 0;
        for (LedgerTransaction t : transactions) {
            if (!card.id.equals(t.cardId) || !LedgerTransaction.EXPENSE.equals(t.kind)) continue;
            Calendar bought = paymentMonthForTransaction(t.dateMillis, card);
            int offset = monthDistance(bought, targetMonth);
            if (t.amount < 0) {
                if (offset == 0) total += t.amount;
            } else if (t.installmentMonths > 1) {
                if (offset >= 0 && offset < t.installmentMonths) total += installmentPart(t.amount, t.installmentMonths, offset);
            } else if (offset == 0) {
                total += t.amount;
            }
        }
        return Math.max(0, total);
    }

    public static long currentAmount(CardAccount card, List<LedgerTransaction> transactions, long now) {
        return amountForPaymentMonth(card, transactions, paymentMonthForNow(card, now));
    }

    public static int progress(long amount, long limit) {
        if (limit <= 0) return 0;
        return (int) Math.min(100, Math.round((double) amount * 100.0 / limit));
    }

    public static int usagePercent(long amount, long limit) {
        if (limit <= 0) return 0;
        return (int) Math.min(999, Math.round((double) amount * 100.0 / limit));
    }

    public static String dateTime(long millis) { return new SimpleDateFormat("M월 d일 HH:mm", Locale.KOREA).format(new Date(millis)); }
    private static void zeroTime(Calendar calendar) {
        calendar.set(Calendar.HOUR_OF_DAY, 0); calendar.set(Calendar.MINUTE, 0); calendar.set(Calendar.SECOND, 0); calendar.set(Calendar.MILLISECOND, 0);
    }
}
