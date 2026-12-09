package com.cardfit.app;

import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Maps each calendar month's card usage to the following month's payment date. */
public final class CardMath {
    private CardMath() {}
    public static String won(long amount) { return NumberFormat.getNumberInstance(Locale.KOREA).format(amount) + "원"; }

    /** This month's spending is always scheduled for payment next month. */
    public static Calendar paymentMonthForNow(CardAccount card, long now) {
        Calendar month = Calendar.getInstance(); month.setTimeInMillis(now); zeroTime(month); month.set(Calendar.DAY_OF_MONTH, 1);
        month.add(Calendar.MONTH, 1);
        return month;
    }

    /** Every transaction belongs to the next month's payment cycle. */
    public static Calendar paymentMonthForTransaction(long millis, CardAccount card) {
        Calendar month = Calendar.getInstance(); month.setTimeInMillis(millis); zeroTime(month); month.set(Calendar.DAY_OF_MONTH, 1);
        month.add(Calendar.MONTH, 1);
        return month;
    }

    public static Calendar periodStartForPaymentMonth(Calendar paymentMonth, CardAccount card) {
        Calendar start = (Calendar) paymentMonth.clone(); start.add(Calendar.MONTH, -1); start.set(Calendar.DAY_OF_MONTH, 1);
        zeroTime(start); return start;
    }

    public static Calendar periodEndForPaymentMonth(Calendar paymentMonth, CardAccount card) {
        Calendar end = (Calendar) paymentMonth.clone(); end.add(Calendar.MONTH, -1);
        end.set(Calendar.DAY_OF_MONTH, end.getActualMaximum(Calendar.DAY_OF_MONTH));
        end.set(Calendar.HOUR_OF_DAY, 23); end.set(Calendar.MINUTE, 59); end.set(Calendar.SECOND, 59); end.set(Calendar.MILLISECOND, 999);
        return end;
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
