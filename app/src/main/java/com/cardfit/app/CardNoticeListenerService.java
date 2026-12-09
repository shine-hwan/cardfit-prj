package com.cardfit.app;

import android.app.Notification;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.os.Build;
import android.os.Bundle;
import java.util.ArrayList;
import java.util.List;
import java.util.Calendar;
import java.util.TreeMap;

/** Reads notification text locally; only public FX reference data is requested for USD approvals. */
public final class CardNoticeListenerService extends NotificationListenerService {
    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null || !isLikelyMessagingPackage(sbn.getPackageName())) return;
        Notification n = sbn.getNotification(); Bundle extras = n.extras;
        String title = extras == null ? "" : String.valueOf(extras.getCharSequence(Notification.EXTRA_TITLE, ""));
        StringBuilder body = new StringBuilder();
        if (extras != null) {
            CharSequence text = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
            if (text == null) text = extras.getCharSequence(Notification.EXTRA_TEXT);
            if (text != null) body.append(text);
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null) for (CharSequence line : lines) if (line != null && !body.toString().contains(line)) body.append(' ').append(line);
        }
        String message = body.toString().trim();
        if (message.isEmpty()) return;
        if (!BankNoticeParser.isCardApprovalOrCancellation(title, message)) return;
        LedgerTransaction transaction = BankNoticeParser.parse(sbn.getPackageName(), title, message, sbn.getPostTime());
        if (transaction == null) {
            transaction = new LedgerTransaction();
            transaction.kind = LedgerTransaction.EXPENSE;
            transaction.amount = 0;
            transaction.dateMillis = sbn.getPostTime();
            transaction.merchant = "문자 승인 확인 필요";
            transaction.memo = message;
            transaction.source = "문자 자동";
            transaction.fingerprint = sbn.getPackageName() + "|" + title + "|" + message + "|" + sbn.getPostTime();
        }

        if (transaction.amount == 0 && "USD".equals(transaction.foreignCurrency)) {
            transaction.memo = String.format(java.util.Locale.KOREA, "환율 확인 필요 · USD %.2f · %s", Math.abs(transaction.foreignAmount), message);
            LedgerTransaction pendingTransaction = transaction;
            new Thread(() -> {
                try {
                    Calendar day = Calendar.getInstance(); day.setTimeInMillis(pendingTransaction.dateMillis);
                    TreeMap<String, Double> rates = FxRateRepository.usdKrwForMonth(day.get(Calendar.YEAR), day.get(Calendar.MONTH));
                    FxRateRepository.applyUsdKrw(pendingTransaction, rates);
                } catch (Exception ignored) { /* Keep the SMS as an editable zero-amount transaction if FX is unavailable. */ }
                saveTransaction(title, message, pendingTransaction);
            }, "cardfit-usd-rate").start();
            return;
        }
        saveTransaction(title, message, transaction);
    }

    private void saveTransaction(String title, String message, LedgerTransaction transaction) {
        synchronized (CardNoticeListenerService.class) {
            LedgerStore store = new LedgerStore(this);
            List<CardAccount> cards = store.cards();
            CardAccount match = CardMatcher.match(cards, title, message);
            if (match != null) transaction.cardId = match.id;

            long oldAmount = match == null ? 0 : CardMath.currentAmount(match, store.transactions(), System.currentTimeMillis());
            long oldOverall = overallAmount(cards, store.transactions());
            if (!store.addTransaction(transaction)) return;
            LedgerStore updated = new LedgerStore(this);
            if (match != null) {
                CardAccount fresh = updated.card(match.id);
                if (fresh != null) ThresholdNotifier.check(this, updated, fresh, oldAmount,
                        CardMath.currentAmount(fresh, updated.transactions(), System.currentTimeMillis()), System.currentTimeMillis());
            }
            ThresholdNotifier.checkOverall(this, updated, oldOverall, overallAmount(updated.cards(), updated.transactions()), System.currentTimeMillis());
        }
    }

    private long overallAmount(List<CardAccount> cards, List<LedgerTransaction> transactions) {
        long total = 0, now = System.currentTimeMillis();
        for (CardAccount card : cards) total += CardMath.currentAmount(card, transactions, now);
        return total;
    }

    private boolean isLikelyMessagingPackage(String packageName) {
        if (packageName == null) return false;
        String p = packageName.toLowerCase();
        return p.contains("messaging") || p.contains("message") || p.contains("sms") || p.contains("mms");
    }
}
