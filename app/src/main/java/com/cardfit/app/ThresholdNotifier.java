package com.cardfit.app;

import android.Manifest;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Notification;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import java.util.Calendar;

public final class ThresholdNotifier {
    public static final String CHANNEL = "card_limits";
    private ThresholdNotifier() {}

    public static void createChannel(Context context) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(new NotificationChannel(CHANNEL, "카드 한도 알림", NotificationManager.IMPORTANCE_DEFAULT));
        }
    }

    public static void check(Context context, LedgerStore store, CardAccount card, long oldAmount, long newAmount, long now) {
        if (card == null) return;
        Calendar paymentMonth = CardMath.paymentMonthForNow(card, now);
        checkBudget(context, store, card.id, CardMath.paymentMonthKey(paymentMonth), card.name,
                card.monthlyLimit, new boolean[]{card.alert80, card.alert90, card.alert100}, oldAmount, newAmount);
    }

    public static void checkOverall(Context context, LedgerStore store, long oldAmount, long newAmount, long now) {
        java.util.TreeSet<String> paymentMonths = new java.util.TreeSet<>();
        for (CardAccount card : store.cards()) paymentMonths.add(CardMath.paymentMonthKey(CardMath.paymentMonthForNow(card, now)));
        String cycleKey = paymentMonths.isEmpty() ? CardMath.paymentMonthKey(calendarAt(now)) : android.text.TextUtils.join(",", paymentMonths);
        checkBudget(context, store, "overall", cycleKey, "전체 카드", store.globalMonthlyLimit(),
                new boolean[]{store.globalAlert80(), store.globalAlert90(), store.globalAlert100()}, oldAmount, newAmount);
    }

    public static final String CHANNEL_REGISTERED = "card_registered";

    /** "삼성 · 80,000원 자동 등록" notice after a card approval/cancellation message was saved automatically. */
    public static void notifyRegistered(Context context, CardAccount card, LedgerTransaction t, long currentAmount) {
        if (card == null || t == null) return;
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                new NotificationChannel(CHANNEL_REGISTERED, "문자 자동 등록 알림", NotificationManager.IMPORTANCE_DEFAULT));
        boolean cancel = t.amount < 0;
        String amount = t.amount == 0 && t.foreignAmount != 0
                ? String.format(java.util.Locale.KOREA, "USD %,.2f (환율 확인 필요)", Math.abs(t.foreignAmount)) : CardMath.won(Math.abs(t.amount));
        String title = card.name + " · " + (cancel ? "취소 " : "") + amount + " 자동 등록";
        String detail = t.merchant + " · " + CardMath.dateTime(t.dateMillis)
                + (t.installmentMonths > 1 ? " · " + t.installmentMonths + "개월 할부" : cancel ? "" : " · 일시불");
        String usage = "이번 결제 예정 " + CardMath.won(currentAmount)
                + (card.monthlyLimit > 0 ? " / 한도 " + CardMath.won(card.monthlyLimit) + " (" + CardMath.usagePercent(currentAmount, card.monthlyLimit) + "%)" : "");
        android.content.Intent open = new android.content.Intent(context, MainActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
        android.app.PendingIntent tap = android.app.PendingIntent.getActivity(context, 0, open,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL_REGISTERED) : new Notification.Builder(context);
        builder.setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(detail)
                .setStyle(new Notification.BigTextStyle().bigText(detail + "\n" + usage))
                .setContentIntent(tap).setAutoCancel(true).setWhen(System.currentTimeMillis()).setShowWhen(true);
        if (Build.VERSION.SDK_INT < 26) builder.setPriority(Notification.PRIORITY_DEFAULT);
        manager.notify(("registered|" + t.id).hashCode(), builder.build());
    }

    private static Calendar calendarAt(long millis) { Calendar calendar = Calendar.getInstance(); calendar.setTimeInMillis(millis); return calendar; }

    private static void checkBudget(Context context, LedgerStore store, String id, String cycleKey, String name,
                                    long limit, boolean[] enabled, long oldAmount, long newAmount) {
        if (limit <= 0 || newAmount <= oldAmount) return;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        int[] thresholds = {80, 90, 100};
        for (int i = 0; i < thresholds.length; i++) {
            int percent = thresholds[i]; long target = Math.round(limit * (percent / 100.0));
            String key = id + "|" + cycleKey + "|" + percent;
            if (!enabled[i] || oldAmount >= target || newAmount < target || store.hasAlert(key)) continue;
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) continue;
            createChannel(context);
            store.markAlert(key);
            String title = name + " 결제 한도 " + percent + "% 도달";
            String message = "결제 예정 " + CardMath.won(newAmount) + " / 설정 한도 " + CardMath.won(limit);
            Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
            builder.setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(message)
                    .setStyle(new Notification.BigTextStyle().bigText(message)).setAutoCancel(true);
            if (Build.VERSION.SDK_INT < 26) builder.setPriority(Notification.PRIORITY_DEFAULT);
            if (manager != null) manager.notify((id + percent).hashCode(), builder.build());
        }
    }
}
