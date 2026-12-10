package com.cardfit.app;

import android.app.Notification;
import android.os.Bundle;
import android.os.Parcelable;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;

/**
 * Reads message-app notification text locally. Message bodies are never written to disk;
 * only the parsed merchant, amount, date and card are stored (encrypted).
 * Only public FX reference data is requested for USD approvals.
 */
public final class CardNoticeListenerService extends NotificationListenerService {
    /** MessagingStyle notifications repeat older unread messages; only look at recent ones. */
    private static final long RECENT_WINDOW_MS = 10L * 60 * 1000;

    private static final String[] KNOWN_MESSAGE_APPS = {
            "com.samsung.android.messaging", "com.google.android.apps.messaging", "com.android.mms",
            "com.android.messaging", "com.lge.message", "com.skt.prod.messaging", "com.kt.mms",
            "com.lguplus.message", "com.lguplus.mms", "com.sec.mms"};

    private static final class IncomingMessage {
        final String sender; final String text; final long time;
        IncomingMessage(String sender, String text, long time) { this.sender = sender; this.text = text; this.time = time; }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null || !isLikelyMessagingPackage(sbn.getPackageName())) return;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return; // The child notification carries the real text.
        boolean handled = false;
        for (IncomingMessage message : extractMessages(n, sbn.getPostTime())) handled |= handle(message);
        if (handled) return;
        // RCS "카드 메시지" (rich cards): the per-message text is often only "카드 메시지" or a title, while
        // the description sits in other notification fields or only in the drawn layout. Read all of it.
        IncomingMessage all = allVisibleText(n, sbn.getPostTime());
        if (all != null) handle(all);
    }

    /** @return true when the message was recognized as an approval for a registered card. */
    private boolean handle(IncomingMessage message) {
        if (message.text.isEmpty()) return false;
        // Only messages for a registered card (issuer + last 4 digits) are registered.
        List<CardAccount> cards = new LedgerStore(this).cards();
        if (cards.isEmpty()) return false;
        CardAccount card = CardMatcher.matchRegistered(cards, message.sender, message.text);
        if (card == null) return false;
        if (!BankNoticeParser.isCardApprovalOrCancellation(message.sender, message.text)) return false;
        LedgerTransaction transaction = BankNoticeParser.parseHistory(message.sender, message.text, message.time, true);
        // Unsupported formats are not stored: the user can share the message to CardFit instead (see README).
        if (transaction == null) return false;
        transaction.source = "문자 자동";
        transaction.cardId = card.id;

        if (transaction.amount == 0 && "USD".equals(transaction.foreignCurrency)) {
            // USD → KRW at the approval-date reference rate, then register in won.
            LedgerTransaction pending = transaction;
            new Thread(() -> {
                boolean converted = false;
                for (int attempt = 0; attempt < 3 && !converted; attempt++) {
                    try {
                        Calendar day = Calendar.getInstance(); day.setTimeInMillis(pending.dateMillis);
                        TreeMap<String, Double> rates = FxRateRepository.usdKrwForMonth(day.get(Calendar.YEAR), day.get(Calendar.MONTH));
                        converted = FxRateRepository.applyUsdKrw(pending, rates);
                    } catch (Exception e) {
                        try { Thread.sleep(5000L * (attempt + 1)); } catch (InterruptedException ignored) { return; }
                    }
                }
                if (!converted) pending.memo = String.format(Locale.KOREA, "환율 확인 필요 · USD %,.2f (원화 금액을 입력해 주세요)", Math.abs(pending.foreignAmount));
                saveTransaction(card.id, pending);
            }, "cardfit-usd-rate").start();
            return true;
        }
        saveTransaction(card.id, transaction);
        return true;
    }

    /**
     * Google Messages / Samsung Messages use MessagingStyle: EXTRA_TEXT may only say "새 메시지 2개",
     * while the actual bodies sit in EXTRA_MESSAGES. Fall back to big text / text lines otherwise.
     */
    private List<IncomingMessage> extractMessages(Notification n, long postTime) {
        ArrayList<IncomingMessage> out = new ArrayList<>();
        Bundle extras = n.extras;
        if (extras == null) return out;
        String title = text(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        if (title.isEmpty()) title = text(extras.getCharSequence(Notification.EXTRA_TITLE));

        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null && messages.length > 0) {
            for (Parcelable p : messages) {
                if (!(p instanceof Bundle)) continue;
                Bundle m = (Bundle) p;
                String body = RichMessageText.toPlainText(text(m.getCharSequence("text")));
                long time = m.getLong("time", postTime);
                if (time <= 0) time = postTime;
                if (postTime - time > RECENT_WINDOW_MS) continue;
                String sender = text(m.getCharSequence("sender"));
                if (sender.isEmpty()) sender = title;
                out.add(new IncomingMessage(sender, body, time));
            }
            if (!out.isEmpty()) return out;
        }

        StringBuilder body = new StringBuilder();
        CharSequence big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        CharSequence normal = extras.getCharSequence(Notification.EXTRA_TEXT);
        if (big != null && big.length() >= (normal == null ? 0 : normal.length())) body.append(big);
        else if (normal != null) body.append(normal);
        CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null) for (CharSequence line : lines) {
            if (line != null && body.indexOf(line.toString()) < 0) body.append('\n').append(line);
        }
        out.add(new IncomingMessage(title, RichMessageText.toPlainText(body.toString().trim()), postTime));
        return out;
    }

    /** Every text field of the notification plus the text drawn in its layout, as one message. */
    private IncomingMessage allVisibleText(Notification n, long postTime) {
        Bundle extras = n.extras;
        if (extras == null) return null;
        String title = text(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        if (title.isEmpty()) title = text(extras.getCharSequence(Notification.EXTRA_TITLE));
        ArrayList<String> pieces = new ArrayList<>();
        String[] keys = {Notification.EXTRA_TITLE_BIG, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT,
                Notification.EXTRA_SUB_TEXT, Notification.EXTRA_SUMMARY_TEXT, Notification.EXTRA_INFO_TEXT};
        for (String key : keys) pieces.add(RichMessageText.toPlainText(text(extras.getCharSequence(key))));
        CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
        if (lines != null) for (CharSequence line : lines) pieces.add(text(line));
        Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages != null) for (Parcelable p : messages) {
            if (!(p instanceof Bundle)) continue;
            Bundle m = (Bundle) p;
            long time = m.getLong("time", postTime);
            if (time > 0 && postTime - time > RECENT_WINDOW_MS) continue;
            pieces.add(RichMessageText.toPlainText(text(m.getCharSequence("text"))));
        }
        pieces.addAll(layoutTexts(n));
        String body = RichMessageText.join(pieces);
        if (body.isEmpty()) return null;
        return new IncomingMessage(title, body, postTime);
    }

    /** Inflates the notification's own layouts (custom card designs) and collects their TextView text. */
    @SuppressWarnings("deprecation")
    private List<String> layoutTexts(Notification n) {
        ArrayList<String> out = new ArrayList<>();
        android.widget.RemoteViews[] views = {n.bigContentView, n.contentView, n.headsUpContentView};
        for (android.widget.RemoteViews rv : views) {
            if (rv == null) continue;
            try {
                android.view.View root = rv.apply(this, new android.widget.FrameLayout(this));
                collectText(root, out);
            } catch (Throwable ignored) { /* Some custom layouts cannot be inflated outside their app. */ }
        }
        return out;
    }

    private static void collectText(android.view.View view, List<String> out) {
        if (view instanceof android.widget.TextView) {
            CharSequence t = ((android.widget.TextView) view).getText();
            if (t != null && t.length() > 0) out.add(t.toString());
        }
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) collectText(group.getChildAt(i), out);
        }
    }

    private static String text(CharSequence value) { return value == null ? "" : value.toString().trim(); }

    private void saveTransaction(String cardId, LedgerTransaction transaction) {
        synchronized (CardNoticeListenerService.class) {
            LedgerStore store = new LedgerStore(this);
            CardAccount match = store.card(cardId);
            if (match == null) return; // Card was deleted meanwhile.
            List<CardAccount> cards = store.cards();
            transaction.cardId = match.id;
            if (isDuplicate(transaction, store.transactions())) return;

            long now = System.currentTimeMillis();
            long oldAmount = CardMath.currentAmount(match, store.transactions(), now);
            long oldOverall = overallAmount(cards, store.transactions());
            if (!store.addTransaction(transaction)) return;
            LedgerStore updated = new LedgerStore(this);
            CardAccount fresh = updated.card(match.id);
            long newAmount = fresh == null ? oldAmount : CardMath.currentAmount(fresh, updated.transactions(), now);
            ThresholdNotifier.notifyRegistered(this, fresh != null ? fresh : match, transaction, newAmount);
            if (fresh != null) ThresholdNotifier.check(this, updated, fresh, oldAmount, newAmount, now);
            ThresholdNotifier.checkOverall(this, updated, oldOverall, overallAmount(updated.cards(), updated.transactions()), now);
        }
    }

    /**
     * Exact duplicate: same content fingerprint. Cross-route duplicate: the same approval already arrived by
     * another route (notification vs. monthly import vs. share) — same amount, same card (or unassigned),
     * within 10 minutes. Two real purchases of equal amount from the same route are kept.
     */
    static boolean isDuplicate(LedgerTransaction candidate, List<LedgerTransaction> existing) {
        for (LedgerTransaction item : existing) {
            if (candidate.fingerprint != null && !candidate.fingerprint.isEmpty() && candidate.fingerprint.equals(item.fingerprint)) return true;
            if (candidate.amount == 0 && candidate.foreignAmount == 0) continue;
            if (String.valueOf(candidate.source).equals(item.source) || "수동".equals(item.source)) continue;
            boolean sameAmount = candidate.amount != 0 ? candidate.amount == item.amount
                    : (item.foreignAmount != 0 && Math.abs(candidate.foreignAmount - item.foreignAmount) < 0.005);
            boolean sameCard = candidate.cardId.isEmpty() || item.cardId.isEmpty() || candidate.cardId.equals(item.cardId);
            if (sameAmount && sameCard && Math.abs(candidate.dateMillis - item.dateMillis) <= RECENT_WINDOW_MS) return true;
        }
        return false;
    }

    private long overallAmount(List<CardAccount> cards, List<LedgerTransaction> transactions) {
        long total = 0, now = System.currentTimeMillis();
        for (CardAccount card : cards) total += CardMath.currentAmount(card, transactions, now);
        return total;
    }

    private boolean isLikelyMessagingPackage(String packageName) {
        if (packageName == null) return false;
        String p = packageName.toLowerCase(Locale.ROOT);
        for (String known : KNOWN_MESSAGE_APPS) if (p.equals(known)) return true;
        return p.contains("messaging") || p.contains("message") || p.contains("sms") || p.contains("mms");
    }
}
