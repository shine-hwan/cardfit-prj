package com.cardfit.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.ProgressDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

public final class MainActivity extends Activity {
    private static final int TAB_HOME = 0, TAB_HISTORY = 1, TAB_CARDS = 2, TAB_SETTINGS = 3, TAB_MONTHLY = 4;
    /** Payment month shown in the 월별 tab (first day 00:00); null → the current payment month. */
    private Calendar monthlyTarget;
    private static final int REQUEST_NOTIFICATIONS = 601;
    private static final int REQUEST_SMS_HISTORY = 602;
    private static final int REQUEST_EXCEL = 603;
    private int tab = TAB_HOME;
    private LedgerStore store;
    private LinearLayout root;
    private LinearLayout content;
    private TextView smsStatus;
    private static final int FILTER_ALL = 0, FILTER_REGISTERED = 1, FILTER_UNREGISTERED = 2;
    /** 내역 tab: which transactions are listed. */
    private int historyFilter = FILTER_ALL;
    private ScrollView scrollView;
    private int renderedTab = -1;
    /** 내역 tab selection mode for bulk delete. */
    private boolean selecting;
    private final java.util.LinkedHashSet<String> selected = new java.util.LinkedHashSet<>();
    /** Last bulk delete, kept until the tab changes so it can be undone. */
    private ArrayList<LedgerTransaction> undoTransactions = new ArrayList<>();
    private ArrayList<String> undoIgnored = new ArrayList<>();
    /** Review list of new automatic registrations: shown at most once per app start unless reopened. */
    private boolean reviewPostponed;
    private AlertDialog reviewDialog;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.rgb(246, 247, 251));
        getWindow().setNavigationBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        store = new LedgerStore(this); ThresholdNotifier.createChannel(this); render();
        Intent intent = getIntent();
        if (intent != null && Intent.ACTION_SEND.equals(intent.getAction())) {
            String shared = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (shared != null && !shared.trim().isEmpty()) handleSharedText(shared);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (root != null) {
            store = new LedgerStore(this);
            if (NoticeSources.autoAddCards(this)) {
                int linked = store.adoptUnregistered(); // 미등록 카드 승인 → 카드 자동 추가
                if (linked > 0) toast("등록 안 된 카드의 승인 " + linked + "건으로 카드를 자동 추가했어요. 카드 탭에서 한도를 설정해 주세요.");
            }
            checkCurrentUsageAlerts(); render();
        }
        if (!reviewPostponed) showAutoRegisteredReview();
    }

    /**
     * 자동 등록 확인: every automatic registration since the last review, each with a checkbox. Checked items
     * are deleted (not a card payment); the rest are kept and marked as reviewed.
     */
    private void showAutoRegisteredReview() {
        if (reviewDialog != null && reviewDialog.isShowing()) return;
        if (store == null) store = new LedgerStore(this);
        List<LedgerTransaction> items = store.unreviewed();
        if (items.isEmpty()) return;
        LinearLayout list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); list.setPadding(dp(18), dp(4), dp(18), dp(8));
        list.addView(text("카드 결제로 판단해 자동 등록한 내역이에요. 결제가 아닌 항목을 체크하면 삭제돼요. 체크하지 않은 항목은 그대로 등록됩니다.", 12, "#5F6378", false), margin(0, 0, 0, 8));
        CheckBox all = check("전체 선택", false); all.setTypeface(Typeface.DEFAULT_BOLD);
        list.addView(all, margin(0, 0, 0, 4));
        ArrayList<CheckBox> boxes = new ArrayList<>();
        for (LedgerTransaction t : items) {
            CardAccount card = store.card(t.cardId);
            String cardName = card != null ? card.name : "미등록 " + (t.detectedIssuer.isEmpty() ? "카드" : t.detectedIssuer)
                    + (t.detectedLastFour.isEmpty() ? "" : " " + t.detectedLastFour);
            String amount = t.amount == 0 && t.foreignAmount != 0 ? String.format(Locale.KOREA, "USD %,.2f", Math.abs(t.foreignAmount))
                    : t.amount == 0 ? "금액 확인 필요" : (t.amount < 0 ? "취소 " : "") + CardMath.won(Math.abs(t.amount));
            CheckBox box = check(amount + " · " + t.merchant + "\n" + CardMath.dateTime(t.dateMillis) + " · " + cardName + " · " + t.source, false);
            box.setTextSize(12); box.setPadding(dp(4), dp(6), 0, dp(6));
            if (card == null) box.setBackground(round("#FFF8F0", 8));
            boxes.add(box); list.addView(box, margin(0, 2, 0, 2));
        }
        ScrollView sc = new ScrollView(this); sc.addView(list);
        reviewDialog = new AlertDialog.Builder(this).setTitle("새로 자동 등록된 내역 " + items.size() + "건")
                .setView(sc).setNeutralButton("나중에", (d, w) -> { reviewPostponed = true; render(); })
                .setPositiveButton("모두 맞아요", null).create();
        Runnable updateButton = () -> {
            int n = 0; for (CheckBox b : boxes) if (b.isChecked()) n++;
            android.widget.Button ok = reviewDialog.getButton(AlertDialog.BUTTON_POSITIVE);
            if (ok != null) ok.setText(n == 0 ? "모두 맞아요" : "체크한 " + n + "건 삭제");
        };
        boolean[] syncing = {false};
        all.setOnCheckedChangeListener((b, on) -> { syncing[0] = true; for (CheckBox x : boxes) x.setChecked(on); syncing[0] = false; updateButton.run(); });
        for (CheckBox b : boxes) b.setOnCheckedChangeListener((x, on) -> {
            if (syncing[0]) return;
            boolean every = true; for (CheckBox y : boxes) every &= y.isChecked();
            all.setOnCheckedChangeListener(null); all.setChecked(every);
            all.setOnCheckedChangeListener((c, v) -> { syncing[0] = true; for (CheckBox z : boxes) z.setChecked(v); syncing[0] = false; updateButton.run(); });
            updateButton.run();
        });
        reviewDialog.setOnShowListener(v -> reviewDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x -> {
            ArrayList<String> delete = new ArrayList<>(), keep = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) (boxes.get(i).isChecked() ? delete : keep).add(items.get(i).id);
            if (!delete.isEmpty() && store.deleteTransactions(delete) < 0) { toast("삭제를 저장하지 못했어요."); return; }
            store.pruneEmptyAutoCards();
            store.markReviewed(keep);
            reviewDialog.dismiss(); render();
            toast(delete.isEmpty() ? keep.size() + "건을 확인했어요." : delete.size() + "건 삭제 · " + keep.size() + "건 등록 유지");
        }));
        reviewDialog.setCanceledOnTouchOutside(false);
        reviewDialog.setOnCancelListener(d -> { reviewPostponed = true; render(); });
        reviewDialog.show();
    }

    private void checkCurrentUsageAlerts() {
        long now = System.currentTimeMillis(); List<LedgerTransaction> items = store.transactions();
        List<CardAccount> cards = store.cards();
        for (CardAccount card : cards) ThresholdNotifier.check(this, store, card, 0, CardMath.currentAmount(card, items, now), now);
        ThresholdNotifier.checkOverall(this, store, 0, totalCardAmount(cards, items, now), now);
    }

    private long totalCardAmount(List<CardAccount> cards, List<LedgerTransaction> items, long now) {
        long total = 0; for (CardAccount c : cards) total += CardMath.currentAmount(c, items, now); return total;
    }

    private void render() {
        store = new LedgerStore(this);
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackgroundColor(Color.WHITE);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            root.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(root);
        root.requestApplyInsets();
        root.addView(buildHeader(), new LinearLayout.LayoutParams(-1, dp(62)));
        int keepScroll = scrollView != null && renderedTab == tab ? scrollView.getScrollY() : 0; renderedTab = tab;
        ScrollView scroll = new ScrollView(this); scrollView = scroll; scroll.setFillViewport(false); scroll.setClipToPadding(false); scroll.setBackgroundColor(color("#F5F6FA"));
        content = new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setPadding(dp(18), dp(12), dp(18), dp(26));
        scroll.addView(content); root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        if (tab == TAB_HOME) renderHome(); else if (tab == TAB_HISTORY) renderHistory(); else if (tab == TAB_MONTHLY) renderMonthly();
        else if (tab == TAB_CARDS) renderCards(); else renderSettings();
        root.addView(buildNavigation(), new LinearLayout.LayoutParams(-1, dp(68)));
        if (keepScroll > 0) scroll.post(() -> scroll.scrollTo(0, keepScroll)); // e.g. while selecting items
    }

    private View buildHeader() {
        LinearLayout bar = new LinearLayout(this); bar.setGravity(Gravity.CENTER_VERTICAL); bar.setPadding(dp(22), dp(8), dp(18), dp(2));
        TextView brand = text("카드결제", 21, "#171A2B", true); TextView fit = text("관리", 21, "#6758E0", true);
        LinearLayout logo = horizontal(); logo.addView(brand); logo.addView(fit); bar.addView(logo, new LinearLayout.LayoutParams(0, -2, 1));
        Button add = button("＋ 카드 등록", "#EEEAFE", "#6758E0"); add.setOnClickListener(v -> openCardEditor(null));
        bar.addView(add); return bar;
    }

    private View buildNavigation() {
        LinearLayout nav = new LinearLayout(this); nav.setOrientation(LinearLayout.HORIZONTAL); nav.setGravity(Gravity.CENTER); nav.setBackgroundColor(Color.WHITE); nav.setElevation(dp(8));
        int[] tabs = {TAB_HOME, TAB_HISTORY, TAB_MONTHLY, TAB_CARDS, TAB_SETTINGS};
        String[] labels = {"홈", "내역", "월별", "카드", "설정"};
        int[] icons = {R.drawable.ic_nav_home, R.drawable.ic_nav_history, R.drawable.ic_nav_monthly, R.drawable.ic_nav_cards, R.drawable.ic_nav_settings};
        int[] iconsOn = {R.drawable.ic_nav_home_on, R.drawable.ic_nav_history_on, R.drawable.ic_nav_monthly_on, R.drawable.ic_nav_cards_on, R.drawable.ic_nav_settings_on};
        for (int i = 0; i < labels.length; i++) {
            final int index = tabs[i]; boolean on = tab == index;
            LinearLayout item = new LinearLayout(this); item.setOrientation(LinearLayout.VERTICAL); item.setGravity(Gravity.CENTER);
            // Icon on a soft pill when selected (vector icons tinted in code).
            android.widget.ImageView icon = new android.widget.ImageView(this);
            icon.setImageResource(on ? iconsOn[i] : icons[i]);
            icon.setImageTintList(android.content.res.ColorStateList.valueOf(color(on ? "#6758E0" : "#9B9EAD")));
            icon.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
            icon.setPadding(dp(4), dp(4), dp(4), dp(4));
            if (on) icon.setBackground(round("#EEEAFE", 16));
            icon.setContentDescription(labels[i]);
            TextView title = text(labels[i], 10, on ? "#6758E0" : "#9B9EAD", on); title.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(56), dp(32)); iconParams.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(icon, iconParams); item.addView(title, margin(0, 3, 0, 0));
            item.setOnClickListener(v -> {
                if (index == TAB_MONTHLY && tab != TAB_MONTHLY) monthlyTarget = null;
                if (index != tab) { selecting = false; selected.clear(); undoTransactions.clear(); undoIgnored.clear(); }
                tab = index; render();
            });
            nav.addView(item, new LinearLayout.LayoutParams(0, -1, 1));
        }
        return nav;
    }

    private void renderHome() {
        List<CardAccount> cards = store.cards(); List<LedgerTransaction> tx = sortedTransactions();
        content.addView(text("카드 결제 예정 현황", 20, "#171A2B", true));
        content.addView(text("각 카드 다음 결제월 기준 · 할부 월 납입액 포함", 11, "#898DA0", false), margin(0, 4, 0, 14));
        int pendingReview = store.unreviewed().size();
        if (pendingReview > 0) {
            LinearLayout review = panel("#EEEAFE", 15); review.setOrientation(LinearLayout.VERTICAL); review.setPadding(dp(15), dp(12), dp(15), dp(12));
            review.addView(text("새로 자동 등록된 내역 " + pendingReview + "건 확인하기", 13, "#4B3FB8", true));
            review.addView(text("카드 결제가 아닌 항목은 체크해서 삭제할 수 있어요 ›", 11, "#6B64A8", false), margin(0, 4, 0, 0));
            review.setOnClickListener(v -> { reviewPostponed = false; showAutoRegisteredReview(); });
            content.addView(review, margin(0, 0, 0, 12));
        }
        int unregistered = 0; for (LedgerTransaction t : tx) if (t.isUnregisteredCard()) unregistered++;
        if (unregistered > 0) {
            LinearLayout hint = panel("#FFF3E6", 15); hint.setOrientation(LinearLayout.VERTICAL); hint.setPadding(dp(15), dp(12), dp(15), dp(12));
            hint.addView(text("미등록 카드 승인 " + unregistered + "건", 13, "#9A5A16", true));
            hint.addView(text("등록하지 않은 카드의 승인 알림이에요. 카드로 등록하거나 한 번에 삭제할 수 있어요 ›", 11, "#9A7650", false), margin(0, 4, 0, 0));
            hint.setOnClickListener(v -> { tab = TAB_HISTORY; historyFilter = FILTER_UNREGISTERED; selecting = false; selected.clear(); render(); });
            content.addView(hint, margin(0, 0, 0, 14));
        }

        long now = System.currentTimeMillis(); long total = totalCardAmount(cards, tx, now);
        long limit = store.globalMonthlyLimit(); // 등록 카드 한도의 합
        LinearLayout summary = panel("#302750", 22); summary.setOrientation(LinearLayout.VERTICAL); summary.setPadding(dp(19), dp(18), dp(19), dp(18));
        summary.addView(text("전체 카드 다음 결제 예정액", 12, "#D9D4F4", false));
        summary.addView(text(CardMath.won(total), 29, Color.WHITE, true), margin(0, 5, 0, 3));
        summary.addView(text("전체 한도(카드 한도 합계) " + CardMath.won(limit), 11, "#D9D4F4", false));
        ProgressBar overall = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); overall.setMax(100);
        overall.setProgress(CardMath.progress(total, limit)); overall.setProgressTintList(android.content.res.ColorStateList.valueOf(color("#F2BC67")));
        overall.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x55FFFFFF));
        summary.addView(overall, margin(0, 14, 0, 7));
        int pct = CardMath.usagePercent(total, limit);
        summary.addView(text("전체 한도 사용률 " + pct + "%  ·  월별 결제 내역 보기 ›", 10, "#E5E1F8", false));
        summary.setOnClickListener(v -> { monthlyTarget = null; tab = TAB_MONTHLY; render(); });
        content.addView(summary, margin(0, 0, 0, 16));

        CardAccount nearest = null; int nearestPct = 0;
        for (CardAccount c : cards) { int p = CardMath.usagePercent(CardMath.currentAmount(c, tx, now), c.monthlyLimit); if (p > nearestPct) { nearest = c; nearestPct = p; } }
        if (nearest != null && nearestPct >= 80) {
            String next = nearestPct >= 100 ? "설정 한도를 넘었어요" : "다음 알림까지 " + CardMath.won(Math.max(0, Math.round(nearest.monthlyLimit * (nearestPct < 90 ? .9 : 1.0)) - CardMath.currentAmount(nearest, tx, System.currentTimeMillis())));
            LinearLayout alert = panel("#FFF7E9", 15); alert.setOrientation(LinearLayout.VERTICAL); alert.setPadding(dp(15), dp(13), dp(15), dp(13));
            alert.addView(text("⚡  " + nearest.name + " 사용률 " + nearestPct + "%", 13, "#8F5B18", true));
            alert.addView(text(next + " · 할부 포함", 11, "#967B56", false), margin(0, 5, 0, 0));
            content.addView(alert, margin(0, 0, 0, 17));
        }

        sectionTitle("내 카드", "＋ 추가", () -> openCardEditor(null));
        if (cards.isEmpty()) emptyCard("등록된 카드가 없어요", "카드를 추가하고 사용한도를 설정해 주세요.", "카드 등록", () -> openCardEditor(null));
        else for (CardAccount card : cards) content.addView(cardView(card, tx, () -> openCardPeriodTransactions(card)), margin(0, 0, 0, 10));

        int globalPct = CardMath.usagePercent(total, limit);
        if (limit > 0 && globalPct >= 80) {
            LinearLayout alert = panel("#FFF7E9", 15); alert.setOrientation(LinearLayout.VERTICAL); alert.setPadding(dp(15), dp(13), dp(15), dp(13));
            alert.addView(text("⚡  전체 결제 한도 " + globalPct + "%", 13, "#8F5B18", true));
            alert.addView(text("카드 한도 합계 " + CardMath.won(limit) + " 중 " + CardMath.won(total) + " · 할부 포함", 11, "#967B56", false), margin(0, 5, 0, 0));
            content.addView(alert, margin(0, 0, 0, 17));
        }

        sectionTitle("최근 내역", "전체 보기", () -> { tab = TAB_HISTORY; render(); });
        if (tx.isEmpty()) emptyCard("아직 내역이 없어요", "수입·지출을 등록하거나 카드 승인 문자를 연결하세요.", "내역 등록", () -> openTransactionEditor(null));
        else for (int i = 0; i < Math.min(3, tx.size()); i++) content.addView(transactionView(tx.get(i)), margin(0, 0, 0, 8));

        LinearLayout sms = panel("#ECF8F3", 15); sms.setOrientation(LinearLayout.VERTICAL); sms.setPadding(dp(15), dp(13), dp(15), dp(13));
        sms.addView(text("카드 승인 알림 자동 등록", 13, "#245F4B", true));
        sms.addView(text(isListenerEnabled() ? "연결됨 · " + enabledSourcesLabel() + " 승인·취소 알림을 자동 등록해요" : "알림 접근을 연결하면 문자·카톡·카드사 앱의 승인 알림을 자동 등록해요", 11, "#577467", false), margin(0, 4, 0, 8));
        Button connect = button(isListenerEnabled() ? "연결 설정 열기" : "알림 접근 연결", "#D8F0E5", "#287D5D");
        connect.setOnClickListener(v -> openListenerSettings()); sms.addView(connect); content.addView(sms, margin(0, 8, 0, 0));
    }

    /** 월별 결제 내역: per payment month, each card's billed amount vs. its limit, then the items billed that month. */
    private void renderMonthly() {
        List<CardAccount> cards = store.cards(); List<LedgerTransaction> tx = sortedTransactions(); long now = System.currentTimeMillis();
        if (monthlyTarget == null) {
            monthlyTarget = cards.isEmpty() ? Calendar.getInstance() : CardMath.paymentMonthForNow(cards.get(0), now);
            monthlyTarget.set(Calendar.DAY_OF_MONTH, 1); monthlyTarget.set(Calendar.HOUR_OF_DAY, 0); monthlyTarget.set(Calendar.MINUTE, 0);
            monthlyTarget.set(Calendar.SECOND, 0); monthlyTarget.set(Calendar.MILLISECOND, 0);
        }
        Calendar target = monthlyTarget;
        content.addView(text("월별 결제 내역", 20, "#171A2B", true));
        content.addView(text("결제월 기준 · 할부는 그 달 납입 회차만, 취소는 차감해서 합산해요.", 11, "#898DA0", false), margin(0, 4, 0, 12));

        LinearLayout selector = horizontal(); selector.setGravity(Gravity.CENTER_VERTICAL);
        Button prev = button("◀", "#EEEAFE", "#6758E0"), next = button("▶", "#EEEAFE", "#6758E0");
        prev.setOnClickListener(v -> { monthlyTarget.add(Calendar.MONTH, -1); render(); });
        next.setOnClickListener(v -> { monthlyTarget.add(Calendar.MONTH, 1); render(); });
        TextView monthLabel = text(target.get(Calendar.YEAR) + "년 " + (target.get(Calendar.MONTH) + 1) + "월 결제", 17, "#171A2B", true);
        monthLabel.setGravity(Gravity.CENTER);
        selector.addView(prev, new LinearLayout.LayoutParams(dp(52), dp(42))); selector.addView(monthLabel, new LinearLayout.LayoutParams(0, -2, 1));
        selector.addView(next, new LinearLayout.LayoutParams(dp(52), dp(42)));
        content.addView(selector, margin(0, 0, 0, 12));
        if (cards.isEmpty()) { emptyCard("등록된 카드가 없어요", "카드를 등록하면 결제월별로 정리해 보여드려요.", "카드 등록", () -> openCardEditor(null)); return; }

        long total = 0, limitSum = 0; long[] amounts = new long[cards.size()];
        for (int i = 0; i < cards.size(); i++) {
            amounts[i] = CardMath.amountForPaymentMonth(cards.get(i), tx, target);
            total += amounts[i]; limitSum += Math.max(0, cards.get(i).monthlyLimit);
        }
        int totalPct = CardMath.usagePercent(total, limitSum);

        // 1) 총정리
        LinearLayout summary = panel("#302750", 22); summary.setOrientation(LinearLayout.VERTICAL); summary.setPadding(dp(19), dp(17), dp(19), dp(17));
        summary.addView(text("전체 카드 결제 금액", 12, "#D9D4F4", false));
        summary.addView(text(CardMath.won(total), 27, Color.WHITE, true), margin(0, 4, 0, 3));
        summary.addView(text("카드 한도 합계 " + CardMath.won(limitSum) + " · 한도율 " + totalPct + "%", 11, "#D9D4F4", false));
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); bar.setMax(100); bar.setProgress(Math.min(100, totalPct));
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(color("#F2BC67")));
        bar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x55FFFFFF));
        summary.addView(bar, margin(0, 12, 0, 0));
        content.addView(summary, margin(0, 0, 0, 12));

        // 2) 카드별 사용금액 · 한도율
        content.addView(text("카드별 정리", 15, "#171A2B", true), margin(2, 0, 0, 8));
        SimpleDateFormat md = new SimpleDateFormat("M.d", Locale.KOREA);
        android.widget.HorizontalScrollView strip = new android.widget.HorizontalScrollView(this); strip.setHorizontalScrollBarEnabled(false);
        strip.setClipToPadding(false); strip.setPadding(0, dp(2), dp(8), dp(8));
        LinearLayout faces = horizontal();
        for (int i = 0; i < cards.size(); i++) {
            CardAccount c = cards.get(i); int pct = CardMath.usagePercent(amounts[i], c.monthlyLimit);
            Calendar due = (Calendar) target.clone(); due.set(Calendar.DAY_OF_MONTH, Math.min(c.paymentDay, due.getActualMaximum(Calendar.DAY_OF_MONTH)));
            String period = md.format(CardMath.periodStartForPaymentMonth(target, c).getTime()) + "–" + md.format(CardMath.periodEndForPaymentMonth(target, c).getTime()) + " 사용분"
                    + (c.monthlyLimit > 0 ? " · 한도 " + CardMath.won(c.monthlyLimit) : "");
            LinearLayout face = cardFace(c, (due.get(Calendar.MONTH) + 1) + "/" + due.get(Calendar.DAY_OF_MONTH) + " 결제", amounts[i], period, pct);
            final CardAccount card = c; face.setOnClickListener(v -> openCardEditor(card));
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(cards.size() == 1 ? getResources().getDisplayMetrics().widthPixels - dp(36) : dp(285), -2);
            fp.rightMargin = dp(10); fp.bottomMargin = dp(4); faces.addView(face, fp);
        }
        strip.addView(faces); content.addView(strip, margin(0, 0, 0, 10));

        // 3) 카드별 결제 항목
        boolean any = false;
        for (int i = 0; i < cards.size(); i++) {
            CardAccount c = cards.get(i); ArrayList<View> rows = new ArrayList<>();
            for (LedgerTransaction t : tx) {
                if (!c.id.equals(t.cardId) || !LedgerTransaction.EXPENSE.equals(t.kind)) continue;
                int offset = CardMath.monthDistance(CardMath.paymentMonthForTransaction(t.dateMillis, c), target);
                long billed; String note;
                if (t.amount < 0) { if (offset != 0) continue; billed = t.amount; note = "취소"; }
                else if (t.installmentMonths > 1) {
                    if (offset < 0 || offset >= t.installmentMonths) continue;
                    billed = CardMath.installmentPart(t.amount, t.installmentMonths, offset);
                    note = "할부 " + (offset + 1) + "/" + t.installmentMonths + "회 · 총 " + CardMath.won(t.amount);
                } else { if (offset != 0) continue; billed = t.amount; note = "일시불"; }
                rows.add(monthItemRow(t, billed, note));
            }
            if (rows.isEmpty()) continue;
            any = true;
            LinearLayout head = horizontal(); head.setGravity(Gravity.CENTER_VERTICAL);
            head.addView(miniCard(c.issuer, shortIssuer(c.issuer)), sized(dp(40), dp(26), 0, 0, dp(9), 0));
            head.addView(text(c.name + " · " + rows.size() + "건", 14, "#171A2B", true), new LinearLayout.LayoutParams(0, -2, 1));
            head.addView(text(CardMath.won(amounts[i]), 14, "#171A2B", true));
            content.addView(head, margin(2, 8, 0, 8));
            for (View r : rows) content.addView(r, margin(0, 0, 0, 7));
        }
        if (!any) content.addView(text("이 달에 결제할 카드 내역이 없어요.", 12, "#898DA0", false), margin(2, 4, 0, 0));
    }

    private View monthItemRow(LedgerTransaction t, long billed, String note) {
        LinearLayout row = panel(Color.WHITE, 13); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(12), dp(9), dp(12), dp(9));
        LinearLayout middle = new LinearLayout(this); middle.setOrientation(LinearLayout.VERTICAL);
        middle.addView(text(t.merchant, 12, "#171A2B", true));
        middle.addView(text(CardMath.dateTime(t.dateMillis) + " · " + note, 9, "#898DA0", false), margin(0, 3, 0, 0));
        row.addView(middle, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(text((billed < 0 ? "−" : "") + CardMath.won(Math.abs(billed)), 12, billed < 0 ? "#3A9D78" : "#171A2B", true));
        row.setOnClickListener(v -> openTransactionEditor(t));
        return row;
    }

    private void renderHistory() {
        content.addView(text("거래 내역", 20, "#171A2B", true));
        content.addView(text("메모는 선택 입력이에요 · 할부는 결제월별 납입액으로 반영돼요. 길게 누르면 여러 건을 선택할 수 있어요.", 11, "#898DA0", false), margin(0, 4, 0, 13));
        if (!selecting) {
            LinearLayout actions = horizontal(); Button income = button("＋ 수입 등록", "#E8F6F0", "#2C8D67");
            Button expense = button("－ 지출 등록", "#6758E0", "#FFFFFF");
            income.setOnClickListener(v -> openTransactionEditor(null, LedgerTransaction.INCOME));
            expense.setOnClickListener(v -> openTransactionEditor(null, LedgerTransaction.EXPENSE));
            LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(0, dp(44), 1); actionParams.rightMargin = dp(6); actions.addView(income, actionParams);
            LinearLayout.LayoutParams expenseParams = new LinearLayout.LayoutParams(0, dp(44), 1); expenseParams.leftMargin = dp(6); actions.addView(expense, expenseParams);
            content.addView(actions, margin(0, 0, 0, 13));
            Button importSms = button("▣  월별 문자 내역 불러오기", "#EEEAFE", "#6758E0"); importSms.setOnClickListener(v -> openMonthlySmsImport());
            content.addView(importSms, margin(0, 0, 0, 8));
            Button pasteSms = button("📋  문자 붙여넣어 등록", "#E8F6F0", "#2C8D67"); pasteSms.setOnClickListener(v -> openPasteMessage());
            content.addView(pasteSms, margin(0, 0, 0, 8));
            Button excel = button("📊  엑셀로 등록 (카드사·사용일자·가맹점·금액·할부)", "#FFF4E5", "#B26A1C"); excel.setOnClickListener(v -> openExcelImport());
            content.addView(excel, margin(0, 0, 0, 12));
        }
        if (!undoTransactions.isEmpty()) {
            LinearLayout undo = panel("#303348", 14); undo.setGravity(Gravity.CENTER_VERTICAL); undo.setPadding(dp(14), dp(8), dp(8), dp(8));
            undo.addView(text(undoTransactions.size() + "건을 삭제했어요", 12, Color.WHITE, false), new LinearLayout.LayoutParams(0, -2, 1));
            Button restore = button("되돌리기", "#4A4E66", "#FFFFFF"); restore.setOnClickListener(v -> undoDelete()); undo.addView(restore);
            content.addView(undo, margin(0, 0, 0, 10));
        }

        List<LedgerTransaction> all = sortedTransactions();
        int registered = 0, unregistered = 0;
        for (LedgerTransaction t : all) { if (isRegisteredCard(t)) registered++; else if (t.isUnregisteredCard()) unregistered++; }
        LinearLayout chips = horizontal();
        String[] chipLabels = {"전체 " + all.size(), "등록 카드 " + registered, "미등록 " + unregistered};
        for (int i = 0; i < chipLabels.length; i++) {
            final int filter = i; boolean on = historyFilter == i;
            String bg = on ? (i == FILTER_UNREGISTERED ? "#D98A2B" : "#6758E0") : "#FFFFFF";
            String fg = on ? "#FFFFFF" : (i == FILTER_UNREGISTERED && unregistered > 0 ? "#B26A1C" : "#5F6378");
            Button chip = button(chipLabels[i], bg, fg);
            chip.setOnClickListener(v -> { historyFilter = filter; selected.clear(); render(); });
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, dp(38), 1); if (i < 2) cp.rightMargin = dp(6); chips.addView(chip, cp);
        }
        content.addView(chips, margin(0, 0, 0, 10));

        List<LedgerTransaction> tx = new ArrayList<>();
        for (LedgerTransaction t : all) {
            if (historyFilter == FILTER_REGISTERED && !isRegisteredCard(t)) continue;
            if (historyFilter == FILTER_UNREGISTERED && !t.isUnregisteredCard()) continue;
            tx.add(t);
        }
        selected.retainAll(ids(tx));

        // Selection / bulk delete bar
        LinearLayout bar = horizontal(); bar.setGravity(Gravity.CENTER_VERTICAL);
        if (selecting) {
            boolean allOn = !tx.isEmpty() && selected.size() == tx.size();
            Button toggle = button(allOn ? "선택 해제" : "전체 선택", "#EEEAFE", "#6758E0");
            toggle.setOnClickListener(v -> { if (allOn) selected.clear(); else selected.addAll(ids(tx)); render(); });
            Button delete = button("삭제 (" + selected.size() + ")", selected.isEmpty() ? "#F1F2F7" : "#D9534F", selected.isEmpty() ? "#9B9EAD" : "#FFFFFF");
            delete.setOnClickListener(v -> { if (!selected.isEmpty()) confirmDelete(new ArrayList<>(selected), "선택한 내역"); });
            Button done = button("완료", "#F1F2F7", "#5F6378"); done.setOnClickListener(v -> { selecting = false; selected.clear(); render(); });
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(0, dp(40), 1); bp.rightMargin = dp(6);
            bar.addView(toggle, bp);
            LinearLayout.LayoutParams dpm = new LinearLayout.LayoutParams(0, dp(40), 1); dpm.rightMargin = dp(6); bar.addView(delete, dpm);
            bar.addView(done, new LinearLayout.LayoutParams(dp(70), dp(40)));
        } else if (!tx.isEmpty()) {
            bar.addView(text(tx.size() + "건", 12, "#707589", true), new LinearLayout.LayoutParams(0, -2, 1));
            if (historyFilter == FILTER_UNREGISTERED) {
                Button deleteAll = button("미등록 전체 삭제", "#FCE9E8", "#C2413D");
                deleteAll.setOnClickListener(v -> confirmDelete(ids(tx), "미등록 카드 내역 전체"));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(36)); lp.rightMargin = dp(6); bar.addView(deleteAll, lp);
            }
            Button select = button("선택", "#EEEAFE", "#6758E0"); select.setOnClickListener(v -> { selecting = true; selected.clear(); render(); });
            bar.addView(select, new LinearLayout.LayoutParams(-2, dp(36)));
        }
        if (bar.getChildCount() > 0) content.addView(bar, margin(0, 0, 0, 10));

        if (historyFilter == FILTER_UNREGISTERED && !selecting) renderUnregisteredGroups(tx);

        if (tx.isEmpty()) {
            if (historyFilter == FILTER_UNREGISTERED) emptyCard("미등록 카드 내역이 없어요", "등록하지 않은 카드의 승인 알림이 오면 여기에 모여요.", "전체 내역 보기", () -> { historyFilter = FILTER_ALL; render(); });
            else if (historyFilter == FILTER_REGISTERED) emptyCard("등록 카드 내역이 없어요", "카드 승인 알림이 오면 자동으로 등록돼요.", "전체 내역 보기", () -> { historyFilter = FILTER_ALL; render(); });
            else emptyCard("내역이 비어 있어요", "수입 또는 지출을 직접 등록할 수 있어요.", "지출 등록", () -> openTransactionEditor(null, LedgerTransaction.EXPENSE));
        }
        // Grouped by day with the day's spending, newest first.
        for (int i = 0; i < tx.size(); i++) {
            LedgerTransaction item = tx.get(i);
            if (i == 0 || !sameDay(tx.get(i - 1).dateMillis, item.dateMillis)) {
                long spent = 0;
                for (int j = i; j < tx.size() && sameDay(tx.get(j).dateMillis, item.dateMillis); j++)
                    if (LedgerTransaction.EXPENSE.equals(tx.get(j).kind)) spent += tx.get(j).amount; else spent -= tx.get(j).amount;
                content.addView(dayHeader(item.dateMillis, spent));
            }
            content.addView(transactionView(item), margin(0, 0, 0, 7));
        }
    }

    private boolean isRegisteredCard(LedgerTransaction t) { return !t.cardId.isEmpty() && store.card(t.cardId) != null; }

    private static ArrayList<String> ids(List<LedgerTransaction> list) {
        ArrayList<String> out = new ArrayList<>(); for (LedgerTransaction t : list) out.add(t.id); return out;
    }

    /** One panel per unregistered card (card company + last 4): count, total, register as card, delete. */
    private void renderUnregisteredGroups(List<LedgerTransaction> tx) {
        java.util.LinkedHashMap<String, ArrayList<LedgerTransaction>> groups = new java.util.LinkedHashMap<>();
        for (LedgerTransaction t : tx) {
            ArrayList<LedgerTransaction> g = groups.get(t.unregisteredKey());
            if (g == null) { g = new ArrayList<>(); groups.put(t.unregisteredKey(), g); }
            g.add(t);
        }
        for (Map.Entry<String, ArrayList<LedgerTransaction>> e : groups.entrySet()) {
            ArrayList<LedgerTransaction> items = e.getValue(); LedgerTransaction first = items.get(0);
            long sum = 0; for (LedgerTransaction t : items) sum += t.amount;
            LinearLayout box = panel("#FFF8F0", 15); box.setOrientation(LinearLayout.VERTICAL); box.setPadding(dp(14), dp(12), dp(14), dp(12));
            box.addView(text(unregisteredCardLabel(first), 13, "#8A4E12", true));
            box.addView(text(items.size() + "건 · 합계 " + CardMath.won(sum) + " · 최근 " + CardMath.dateTime(first.dateMillis), 11, "#9A7650", false), margin(0, 4, 0, 9));
            LinearLayout row = horizontal();
            Button register = button("카드로 등록", "#D98A2B", "#FFFFFF");
            register.setOnClickListener(v -> {
                CardAccount template = new CardAccount();
                template.issuer = first.detectedIssuer; template.lastFour = first.detectedLastFour;
                template.name = first.detectedIssuer + "카드" + (first.detectedLastFour.isEmpty() ? "" : " " + first.detectedLastFour);
                openCardEditor(null, template);
            });
            Button delete = button("이 카드 내역 삭제", "#FCE9E8", "#C2413D");
            delete.setOnClickListener(v -> confirmDelete(ids(items), unregisteredCardLabel(first) + " 내역"));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, dp(38), 1); rp.rightMargin = dp(6); row.addView(register, rp);
            row.addView(delete, new LinearLayout.LayoutParams(0, dp(38), 1));
            box.addView(row); content.addView(box, margin(0, 0, 0, 10));
        }
    }

    private String unregisteredCardLabel(LedgerTransaction t) {
        return (t.detectedIssuer.isEmpty() ? "카드사 미확인" : t.detectedIssuer) + " · " + (t.detectedLastFour.isEmpty() ? "카드번호 없음" : "끝자리 " + t.detectedLastFour);
    }

    /** Asks before deleting; unregistered cards in the set can be ignored so their notices stop being stored. */
    private void confirmDelete(List<String> idList, String what) {
        if (idList.isEmpty()) return;
        java.util.HashSet<String> idSet = new java.util.HashSet<>(idList);
        java.util.LinkedHashSet<String> keys = new java.util.LinkedHashSet<>();
        for (LedgerTransaction t : store.transactions()) if (idSet.contains(t.id) && t.isUnregisteredCard()) keys.add(t.unregisteredKey());
        LinearLayout form = form();
        form.addView(text(what + " " + idList.size() + "건을 삭제해요. 삭제한 내역은 합계와 한도 계산에서 빠지고, 내역 화면 위쪽의 ‘되돌리기’로 복구할 수 있어요.", 12, "#44485C", false));
        CheckBox ignore = check("이 미등록 카드(" + keys.size() + "개)의 승인 알림은 앞으로 저장하지 않기", true);
        if (!keys.isEmpty()) form.addView(ignore, margin(0, 10, 0, 0));
        new AlertDialog.Builder(this).setTitle(idList.size() + "건을 삭제할까요?").setView(form)
                .setNegativeButton("취소", null)
                .setPositiveButton("삭제", (d, w) -> {
                    ArrayList<LedgerTransaction> removed = new ArrayList<>();
                    for (LedgerTransaction t : store.transactions()) if (idSet.contains(t.id)) removed.add(t);
                    int count = store.deleteTransactions(idList);
                    if (count < 0) { toast("삭제를 저장하지 못했어요."); return; }
                    store.pruneEmptyAutoCards();
                    ArrayList<String> ignored = new ArrayList<>();
                    if (!keys.isEmpty() && ignore.isChecked()) {
                        for (String k : keys) if (!store.isIgnoredCard(k)) ignored.add(k);
                        store.ignoreCards(ignored);
                    }
                    undoTransactions = removed; undoIgnored = ignored;
                    selecting = false; selected.clear(); render();
                }).show();
    }

    private void undoDelete() {
        int restored = 0;
        for (LedgerTransaction t : undoTransactions) if (store.addTransaction(t)) restored++;
        if (!undoIgnored.isEmpty()) store.unignoreCards(undoIgnored);
        undoTransactions = new ArrayList<>(); undoIgnored = new ArrayList<>();
        toast(restored + "건을 되돌렸어요."); render();
    }

    private void renderCards() {
        content.addView(text("카드 및 한도 설정", 20, "#171A2B", true));
        content.addView(text("카드마다 월 상한, 사용기간, 결제일과 알림 기준을 따로 관리합니다.", 11, "#898DA0", false), margin(0, 4, 0, 15));
        Button add = button("＋ 카드 등록", "#6758E0", "#FFFFFF"); add.setOnClickListener(v -> openCardEditor(null)); content.addView(add, margin(0, 0, 0, 13));
        List<CardAccount> cards = store.cards(); List<LedgerTransaction> tx = store.transactions();
        for (CardAccount card : cards) content.addView(cardView(card, tx), margin(0, 0, 0, 10));
        if (cards.isEmpty()) emptyCard("카드를 먼저 등록해 주세요", "카드사 이름, 카드별 상한액, 이용기간, 결제일을 입력할 수 있어요.", "카드 등록", () -> openCardEditor(null));
    }

    private void renderSettings() {
        content.addView(text("알림 및 문자 연결", 20, "#171A2B", true));
        content.addView(text("가계부 데이터는 이 기기에 암호화해 보관하며 외부 서버로 보내지 않습니다.", 11, "#898DA0", false), margin(0, 4, 0, 15));
        LinearLayout overall = panel(Color.WHITE, 17); overall.setOrientation(LinearLayout.VERTICAL); overall.setPadding(dp(16), dp(15), dp(16), dp(15));
        overall.addView(text("전체 카드 월 결제 한도", 14, "#171A2B", true));
        overall.addView(text(store.globalMonthlyLimit() > 0 ? CardMath.won(store.globalMonthlyLimit()) + " · 등록 카드 한도 합계 (카드 탭에서 카드별로 변경)" : "카드에 월 한도를 입력하면 그 합계가 전체 한도가 돼요", 11, "#707589", false), margin(0, 5, 0, 10));
        Button global = button("전체 한도 알림 기준 설정", "#EEEAFE", "#6758E0"); global.setOnClickListener(v -> openGlobalLimitEditor()); overall.addView(global);
        content.addView(overall, margin(0, 0, 0, 11));
        LinearLayout permission = panel(Color.WHITE, 17); permission.setOrientation(LinearLayout.VERTICAL); permission.setPadding(dp(16), dp(15), dp(16), dp(15));
        permission.addView(text("카드 승인 알림 자동 등록", 14, "#171A2B", true));
        permission.addView(text(isListenerEnabled() ? "켜짐 · 아래에서 고른 앱의 카드 승인·취소 알림을 등록합니다. 알림 본문은 기기 안에서만 읽고 저장하지 않아요." : "꺼짐 · 알림 접근을 허용하면 문자·카카오톡·카드사 앱의 승인·취소 알림을 자동 등록합니다.", 11, "#707589", false), margin(0, 6, 0, 8));
        String[][] sources = {
                {NoticeSources.SMS, "문자 (SMS·장문·RCS)"},
                {NoticeSources.KAKAO, "카카오톡 알림톡 (카드사·은행 채널만)"},
                {NoticeSources.CARD_APP, "카드사 앱 푸시"},
                {NoticeSources.OTHER, "기타 모든 앱 (페이 앱 등 · 오인식 가능)"}};
        for (String[] source : sources) {
            CheckBox box = check(source[1], NoticeSources.enabled(this, source[0]));
            box.setOnCheckedChangeListener((b, on) -> NoticeSources.setEnabled(this, source[0], on));
            permission.addView(box);
        }
        CheckBox keepUnregistered = check("등록 안 된 카드 승인도 저장", NoticeSources.saveUnregistered(this));
        keepUnregistered.setOnCheckedChangeListener((b, on) -> NoticeSources.setSaveUnregistered(this, on));
        permission.addView(keepUnregistered, margin(0, 4, 0, 0));
        CheckBox autoAdd = check("등록 안 된 카드는 카드로 자동 추가 (카드사 + 끝 4자리)", NoticeSources.autoAddCards(this));
        autoAdd.setOnCheckedChangeListener((b, on) -> NoticeSources.setAutoAddCards(this, on));
        permission.addView(autoAdd, margin(0, 0, 0, 8));
        int ignoredCount = store.ignoredCardCount();
        if (ignoredCount > 0) {
            LinearLayout ignoredRow = horizontal(); ignoredRow.setGravity(Gravity.CENTER_VERTICAL);
            ignoredRow.addView(text("저장하지 않는 미등록 카드 " + ignoredCount + "개", 11, "#707589", false), new LinearLayout.LayoutParams(0, -2, 1));
            Button reset = button("초기화", "#F1F2F7", "#5F6378");
            reset.setOnClickListener(v -> { store.clearIgnoredCards(); toast("미등록 카드 무시 목록을 비웠어요."); render(); });
            ignoredRow.addView(reset); permission.addView(ignoredRow, margin(0, 0, 0, 8));
        }
        Button link = button(isListenerEnabled() ? "알림 접근 설정" : "알림 접근 허용하기", "#EEEAFE", "#6758E0");
        link.setOnClickListener(v -> openListenerSettings()); permission.addView(link); content.addView(permission, margin(0, 0, 0, 11));

        LinearLayout historyImport = panel(Color.WHITE, 17); historyImport.setOrientation(LinearLayout.VERTICAL); historyImport.setPadding(dp(16), dp(15), dp(16), dp(15));
        historyImport.addView(text("월별 문자 내역 가져오기", 14, "#171A2B", true));
        historyImport.addView(text("선택한 달의 문자함에서 카드 승인·취소 문자를 찾아 거래로 추가합니다. 문자는 기기 안에서만 처리합니다.", 11, "#707589", false), margin(0, 6, 0, 11));
        Button importHistory = button("월과 가져올 내역 선택", "#EEEAFE", "#6758E0"); importHistory.setOnClickListener(v -> openMonthlySmsImport()); historyImport.addView(importHistory);
        content.addView(historyImport, margin(0, 0, 0, 11));

        LinearLayout notification = panel(Color.WHITE, 17); notification.setOrientation(LinearLayout.VERTICAL); notification.setPadding(dp(16), dp(15), dp(16), dp(15));
        notification.addView(text("한도 도달 알림", 14, "#171A2B", true));
        notification.addView(text("카드별 80% · 90% · 100% 도달 시 알림을 표시합니다. 카드 설정에서 기준별로 끌 수 있어요.", 11, "#707589", false), margin(0, 6, 0, 11));
        Button notif = button(notificationsEnabled() ? "알림 권한 켜짐" : "기기 알림 허용하기", "#F1F2F7", "#5F6378");
        notif.setOnClickListener(v -> requestNotifications()); notification.addView(notif); content.addView(notification, margin(0, 0, 0, 11));

        LinearLayout share = panel(Color.WHITE, 17); share.setOrientation(LinearLayout.VERTICAL); share.setPadding(dp(16), dp(15), dp(16), dp(15));
        share.addView(text("문자 자동 등록을 쓸 수 없는 경우", 14, "#171A2B", true));
        share.addView(text("문자 앱에서 카드 승인 문자를 ‘공유 → 카드핏’으로 보내면 직접 확인해 저장할 수 있습니다. 거래 금액과 카드가 맞는지 등록 후 확인해 주세요.", 11, "#707589", false), margin(0, 6, 0, 0));
        content.addView(share, margin(0, 0, 0, 11));
        if (!store.loadError().isEmpty()) { TextView error = text(store.loadError(), 11, "#B64B4B", false); content.addView(error, margin(0, 8, 0, 0)); }
    }

    private View cardView(CardAccount c, List<LedgerTransaction> tx) { return cardView(c, tx, () -> openCardEditor(c)); }

    private View cardView(CardAccount c, List<LedgerTransaction> tx, Runnable onClick) {
        long now = System.currentTimeMillis(), amount = CardMath.currentAmount(c, tx, now);
        int pct = CardMath.usagePercent(amount, c.monthlyLimit);
        LinearLayout wrap = new LinearLayout(this); wrap.setOrientation(LinearLayout.VERTICAL);
        String caption = "이번 사용 기간 " + CardMath.periodLabel(c, now) + (c.monthlyLimit > 0 ? "  ·  한도 " + CardMath.won(c.monthlyLimit) : "");
        LinearLayout face = cardFace(c, "결제 " + CardMath.paymentDateLabel(c, now), amount, caption, pct);
        wrap.addView(face);
        long installment = activeInstallmentTotal(c, tx, now);
        TextView info = text("알림 " + thresholdsLabel(c) + "  ·  할부 월 납입액 " + CardMath.won(installment) + " 포함", 10, "#777B8D", false);
        wrap.addView(info, margin(6, 6, 0, 0));
        wrap.setOnClickListener(v -> onClick.run()); face.setOnClickListener(v -> onClick.run());
        return wrap;
    }

    /** Home card tap: approvals in the card's current usage period, plus earlier installments billed this time. */
    private void openCardPeriodTransactions(CardAccount card) {
        long now = System.currentTimeMillis();
        Calendar paymentMonth = CardMath.paymentMonthForNow(card, now);
        long start = CardMath.periodStartForPaymentMonth(paymentMonth, card).getTimeInMillis();
        long end = CardMath.periodEndForPaymentMonth(paymentMonth, card).getTimeInMillis();
        ArrayList<LedgerTransaction> inPeriod = new ArrayList<>(), carried = new ArrayList<>();
        long approved = 0, cancelled = 0, carriedSum = 0;
        for (LedgerTransaction t : sortedTransactions()) {
            if (!card.id.equals(t.cardId) || !LedgerTransaction.EXPENSE.equals(t.kind)) continue;
            if (t.dateMillis >= start && t.dateMillis <= end) {
                inPeriod.add(t);
                if (t.amount < 0) cancelled += -t.amount; else approved += t.amount;
            } else if (t.dateMillis < start && t.amount > 0 && t.installmentMonths > 1) {
                int offset = CardMath.monthDistance(CardMath.paymentMonthForTransaction(t.dateMillis, card), paymentMonth);
                if (offset >= 0 && offset < t.installmentMonths) { carried.add(t); carriedSum += CardMath.installmentPart(t.amount, t.installmentMonths, offset); }
            }
        }
        long due = CardMath.currentAmount(card, store.transactions(), now);

        LinearLayout list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); list.setPadding(dp(16), dp(4), dp(16), dp(12));
        list.addView(text("사용 기간 " + CardMath.periodLabel(card, now) + " · " + CardMath.paymentDateLabel(card, now) + " 결제", 11, "#707589", false));
        list.addView(text("결제 예정 " + CardMath.won(due) + (card.monthlyLimit > 0 ? " / 한도 " + CardMath.won(card.monthlyLimit) + " (" + CardMath.usagePercent(due, card.monthlyLimit) + "%)" : ""), 14, "#171A2B", true), margin(0, 6, 0, 2));
        list.addView(text("승인 " + inPeriod.size() + "건 " + CardMath.won(approved) + (cancelled > 0 ? " · 취소 " + CardMath.won(cancelled) : "")
                + (carriedSum > 0 ? " · 이전 할부 납입 " + CardMath.won(carriedSum) : "") + " · 할부는 이번 회차만 합산", 10, "#898DA0", false), margin(0, 0, 0, 10));
        AlertDialog[] dialog = new AlertDialog[1];
        if (inPeriod.isEmpty()) list.addView(text("이번 사용 기간에 승인 내역이 없어요.", 12, "#898DA0", false), margin(0, 6, 0, 6));
        for (LedgerTransaction t : inPeriod) {
            View row = transactionView(t); row.setOnClickListener(v -> { if (dialog[0] != null) dialog[0].dismiss(); openTransactionEditor(t); });
            list.addView(row, margin(0, 0, 0, 7));
        }
        if (!carried.isEmpty()) {
            list.addView(text("이전 사용 기간 할부 (이번 결제 회차)", 12, "#171A2B", true), margin(0, 10, 0, 6));
            for (LedgerTransaction t : carried) {
                View row = transactionView(t); row.setOnClickListener(v -> { if (dialog[0] != null) dialog[0].dismiss(); openTransactionEditor(t); });
                list.addView(row, margin(0, 0, 0, 7));
            }
        }
        android.widget.ScrollView scroll = new android.widget.ScrollView(this); scroll.addView(list);
        dialog[0] = new AlertDialog.Builder(this).setTitle(card.name + (card.lastFour.isEmpty() ? "" : " · 끝 " + card.lastFour) + " 이번 달 승인")
                .setView(scroll).setPositiveButton("닫기", null).setNeutralButton("카드 설정", (d, w) -> openCardEditor(card)).create();
        dialog[0].show();
    }

    private long activeInstallmentTotal(CardAccount c, List<LedgerTransaction> tx, long now) {
        long sum = 0; java.util.Calendar target = CardMath.paymentMonthForNow(c, now);
        for (LedgerTransaction t : tx) if (t.cardId.equals(c.id) && t.amount > 0 && t.installmentMonths > 1) {
            java.util.Calendar bought = CardMath.paymentMonthForTransaction(t.dateMillis, c); int offset = CardMath.monthDistance(bought, target);
            if (offset >= 0 && offset < t.installmentMonths) sum += CardMath.installmentPart(t.amount, t.installmentMonths, offset);
        }
        return sum;
    }

    private String thresholdsLabel(CardAccount c) {
        ArrayList<String> s = new ArrayList<>(); if (c.alert80) s.add("80%"); if (c.alert90) s.add("90%"); if (c.alert100) s.add("100%");
        return s.isEmpty() ? "끔" : android.text.TextUtils.join(" · ", s);
    }

    private View transactionView(LedgerTransaction t) {
        CardAccount card = store.card(t.cardId);
        boolean unregistered = card == null && t.isUnregisteredCard();
        String cardLabel = card != null ? card.name : unregistered ? "미등록 " + (t.detectedIssuer.isEmpty() ? "카드" : t.detectedIssuer) + (t.detectedLastFour.isEmpty() ? "" : " " + t.detectedLastFour)
                : (t.isAutoRegistered() ? "카드 확인 필요" : "현금 / 계좌");
        String installment = "";
        if (LedgerTransaction.EXPENSE.equals(t.kind) && t.installmentMonths > 1 && card != null) {
            int i = CardMath.installmentIndex(card, t, System.currentTimeMillis());
            if (i > t.installmentMonths) installment = " · 할부 " + t.installmentMonths + "개월 · 납부 완료";
            else if (i >= 1) {
                long part = CardMath.installmentPart(t.amount, t.installmentMonths, i - 1);
                installment = " · 할부 " + i + "/" + t.installmentMonths + "회 · 이번 결제 " + CardMath.won(part);
            } else installment = " · 할부 " + t.installmentMonths + "개월";
        }
        boolean isSelected = selecting && selected.contains(t.id);
        LinearLayout row = panel(isSelected ? "#E6E1FF" : unregistered ? "#FFFBF6" : "#FFFFFF", 15); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(12), dp(10), dp(12), dp(10));
        String glyph = LedgerTransaction.INCOME.equals(t.kind) ? "↑" : LedgerTransaction.SOURCE_KAKAO_AUTO.equals(t.source) ? "💬"
                : LedgerTransaction.SOURCE_APP_AUTO.equals(t.source) ? "🔔" : t.isAutoRegistered() ? "✉" : "₩";
        if (selecting) glyph = isSelected ? "✓" : "";
        TextView icon;
        LinearLayout.LayoutParams ip;
        String issuerForBadge = card != null ? card.issuer : t.detectedIssuer;
        if (!selecting && LedgerTransaction.EXPENSE.equals(t.kind) && !issuerForBadge.isEmpty()) {
            icon = miniCard(issuerForBadge, shortIssuer(BankNoticeParser.issuer(issuerForBadge).isEmpty() ? issuerForBadge : BankNoticeParser.issuer(issuerForBadge)));
            ip = new LinearLayout.LayoutParams(dp(42), dp(28));
        } else {
            icon = text(glyph, 15, isSelected ? "#FFFFFF" : LedgerTransaction.INCOME.equals(t.kind) ? "#2C8D67" : unregistered ? "#C77A26" : "#685BDD", true);
            icon.setGravity(Gravity.CENTER); icon.setBackground(round(isSelected ? "#6758E0" : selecting ? "#E3E4EC" : unregistered ? "#FDEBD6" : "#F1EEFF", 11));
            ip = new LinearLayout.LayoutParams(dp(42), dp(36));
        }
        ip.rightMargin = dp(11); row.addView(icon, ip);
        LinearLayout middle = new LinearLayout(this); middle.setOrientation(LinearLayout.VERTICAL);
        TextView merchantView = text(t.merchant, 13, "#171A2B", true); merchantView.setSingleLine(true); merchantView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        middle.addView(merchantView);
        String detail = t.memo == null ? "" : t.memo;
        if (t.amount == 0 && t.isAutoRegistered()) detail = "금액 확인 필요 · " + detail;
        if (detail.length() > 55) detail = detail.substring(0, 55) + "…";
        String time = tab == TAB_HISTORY ? new SimpleDateFormat("HH:mm", Locale.KOREA).format(new java.util.Date(t.dateMillis)) : CardMath.dateTime(t.dateMillis);
        TextView sub = text(time + " · " + cardLabel + installment + (detail.isEmpty() ? "" : "\n" + detail), 10, "#898DA0", false);
        sub.setMaxLines(2); sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        middle.addView(sub, margin(0, 3, 0, 0));
        row.addView(middle, new LinearLayout.LayoutParams(0, -2, 1));
        boolean positive = LedgerTransaction.INCOME.equals(t.kind) || t.amount < 0;
        String amountLabel = t.amount == 0 && t.isAutoRegistered() ? "확인 필요" : (positive ? "+" : "−") + CardMath.won(Math.abs(t.amount));
        row.addView(text(amountLabel, 13, t.amount == 0 ? "#D58035" : positive ? "#3A9D78" : unregistered ? "#9B9EAD" : "#171A2B", true));
        row.setOnClickListener(v -> {
            if (!selecting) { openTransactionEditor(t); return; }
            if (!selected.remove(t.id)) selected.add(t.id);
            render();
        });
        if (tab == TAB_HISTORY) row.setOnLongClickListener(v -> {
            if (!selecting) { selecting = true; selected.clear(); }
            selected.add(t.id); render(); return true;
        });
        return row;
    }

    private List<LedgerTransaction> sortedTransactions() {
        ArrayList<LedgerTransaction> list = new ArrayList<>(store.transactions());
        Collections.sort(list, (a, b) -> Long.compare(b.dateMillis, a.dateMillis)); return list;
    }

    private void sectionTitle(String title, String action, Runnable click) {
        LinearLayout row = horizontal(); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(2), dp(1), 0, dp(9));
        row.addView(text(title, 15, "#171A2B", true), new LinearLayout.LayoutParams(0, -2, 1));
        Button btn = button(action, "#F0EEFD", "#6758E0"); btn.setOnClickListener(v -> click.run()); row.addView(btn); content.addView(row);
    }

    private void emptyCard(String title, String subtitle, String action, Runnable click) {
        LinearLayout box = panel(Color.WHITE, 16); box.setOrientation(LinearLayout.VERTICAL); box.setGravity(Gravity.CENTER); box.setPadding(dp(18), dp(20), dp(18), dp(18));
        box.addView(text(title, 13, "#303348", true)); box.addView(text(subtitle, 10, "#898DA0", false), margin(0, 5, 0, 10));
        Button btn = button(action, "#6758E0", "#FFFFFF"); btn.setOnClickListener(v -> click.run()); box.addView(btn); content.addView(box, margin(0, 0, 0, 13));
    }

    private void openCardEditor(CardAccount existing) { openCardEditor(existing, null); }

    /** @param template prefilled values for a new card (e.g. from an unregistered approval notice). */
    private void openCardEditor(CardAccount existing, CardAccount template) {
        final CardAccount card = existing != null ? copy(existing) : template != null ? template : new CardAccount();
        LinearLayout form = form();
        EditText issuer = field("카드사 (예: KB국민, 신한, 현대)", card.issuer, InputType.TYPE_CLASS_TEXT);
        EditText name = field("카드 이름", card.name, InputType.TYPE_CLASS_TEXT);
        EditText last4 = field("끝 4자리 (선택 · 가려진 자리는 *, 예: 1*3*)", card.lastFour, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        // Digits and '*' only (x / ＊ are turned into '*'): card companies often mask digits, e.g. "1*3*".
        last4.setFilters(new android.text.InputFilter[]{(src, start, end, dst, dstart, dend) -> {
            StringBuilder ok = new StringBuilder();
            for (int i = start; i < end; i++) {
                char ch = src.charAt(i);
                if (Character.isDigit(ch)) ok.append(ch);
                else if (ch == '*' || ch == '＊' || ch == 'x' || ch == 'X') ok.append('*');
            }
            return ok.length() == end - start && ok.toString().equals(src.subSequence(start, end).toString()) ? null : ok;
        }, new android.text.InputFilter.LengthFilter(4)});
        EditText smsSender = field("승인 문자 발신번호 (선택, 예: 1588-1234)", card.smsSender, InputType.TYPE_CLASS_PHONE);
        EditText limit = moneyField("월 상한액 (원, 예: 1,000,000)", card.monthlyLimit);
        EditText periodStart = field("사용 기간 시작일 (1–31)", String.valueOf(CardMath.startDay(card)), InputType.TYPE_CLASS_NUMBER);
        periodStart.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(2)});
        EditText payment = field("매월 결제일 (1–31)", String.valueOf(card.paymentDay), InputType.TYPE_CLASS_NUMBER);
        payment.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(2)});
        CheckBox a80 = check("80% 도달 알림", card.alert80), a90 = check("90% 도달 알림", card.alert90), a100 = check("100% 도달 알림", card.alert100);
        addField(form, "카드사", issuer); addField(form, "카드 별칭", name); addField(form, "문자 매칭용 끝 4자리", last4);
        addField(form, "승인 문자 발신번호", smsSender);
        addField(form, "카드별 월 결제 한도", limit);
        addField(form, "사용 기간 시작일", periodStart);
        TextView periodHint = text("", 10, "#707589", false);
        form.addView(periodHint, margin(0, 5, 0, 3));
        addField(form, "결제일 (사용 기간이 끝난 다음 달)", payment);
        Runnable updatePeriodHint = () -> {
            int s; try { s = Integer.parseInt(value(periodStart)); } catch (Exception e) { s = 0; }
            if (s < 1 || s > 31) { periodHint.setText("사용 기간 시작일을 1–31 사이로 입력해 주세요. 카드사 이용대금명세서의 이용기간 시작일과 같게 맞추면 돼요."); return; }
            CardAccount preview = new CardAccount(); preview.periodStartDay = s;
            try { preview.paymentDay = Integer.parseInt(value(payment)); } catch (Exception ignored) { }
            long now = System.currentTimeMillis();
            periodHint.setText("사용 기간: " + CardMath.periodRule(s) + "\n이번 기간 " + CardMath.periodLabel(preview, now)
                    + " 사용액을 합산하고, " + CardMath.paymentDateLabel(preview, now) + "에 결제하는 기준으로 계산해요.");
        };
        android.text.TextWatcher periodWatcher = new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void afterTextChanged(android.text.Editable e) { updatePeriodHint.run(); }
        };
        periodStart.addTextChangedListener(periodWatcher); payment.addTextChangedListener(periodWatcher);
        updatePeriodHint.run();
        form.addView(text("한도 알림 기준", 12, "#44485C", true), margin(0, 7, 0, 2)); form.addView(a80); form.addView(a90); form.addView(a100);
        ScrollView sc = new ScrollView(this); sc.addView(form); sc.setFillViewport(true);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(existing == null ? "카드 등록" : "카드 설정")
                .setView(sc).setNegativeButton("취소", null).setPositiveButton("저장", null)
                .setNeutralButton(existing == null ? null : "삭제", null).create();
        dialog.setOnShowListener(v -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x -> {
                try {
                    card.autoCreated = false; // The user has looked at it and set the limit.
                    card.issuer = value(issuer); card.name = value(name); card.lastFour = value(last4); card.smsSender = value(smsSender);
                    if (card.issuer.isEmpty() || card.name.isEmpty()) throw new IllegalArgumentException("카드사와 카드 이름을 입력해 주세요.");
                    if (!card.lastFour.isEmpty() && CardMatcher.cardFour(card).isEmpty())
                        throw new IllegalArgumentException("끝 4자리는 숫자 4개, 또는 숫자 2개 이상과 *로 입력해 주세요. 예: 1234, 1*3*");
                    card.monthlyLimit = moneyValue(limit); if (card.monthlyLimit <= 0) throw new IllegalArgumentException("월 상한액은 1원 이상이어야 해요.");
                    card.periodStartDay = day(periodStart, "사용 기간 시작일");
                    card.periodEndDay = card.periodStartDay == 1 ? 31 : card.periodStartDay - 1;
                    card.paymentDay = day(payment, "결제일");
                    card.alert80 = a80.isChecked(); card.alert90 = a90.isChecked(); card.alert100 = a100.isChecked();
                    if (!store.saveCard(card)) throw new IllegalArgumentException("저장에 실패했어요.");
                    int linked = store.assignUnregistered(card);
                    dialog.dismiss(); checkCurrentUsageAlerts(); render();
                    toast(linked > 0 ? "카드를 저장하고 미등록 내역 " + linked + "건을 이 카드에 연결했어요." : "카드 설정을 저장했어요.");
                } catch (Exception e) { toast(e.getMessage() == null ? "입력한 내용을 확인해 주세요." : e.getMessage()); }
            });
            if (existing != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(x -> new AlertDialog.Builder(this)
                    .setTitle("카드를 삭제할까요?").setMessage("이 카드에 연결된 거래 내역도 함께 삭제됩니다.")
                    .setNegativeButton("취소", null).setPositiveButton("삭제", (d, w) -> { store.deleteCard(card.id); dialog.dismiss(); render(); }).show());
        });
        dialog.show();
    }

    private void openGlobalLimitEditor() {
        LinearLayout form = form();
        long sum = store.globalMonthlyLimit();
        CheckBox a80 = check("전체 80% 알림", store.globalAlert80()), a90 = check("전체 90% 알림", store.globalAlert90()), a100 = check("전체 100% 알림", store.globalAlert100());
        form.addView(text("전체 한도는 등록한 카드의 월 한도를 모두 더한 금액이에요. 카드별 한도를 바꾸면 자동으로 바뀝니다.", 11, "#707589", false), margin(0, 0, 0, 9));
        form.addView(text("현재 전체 한도: " + (sum > 0 ? CardMath.won(sum) : "없음 (카드 한도 미입력)"), 15, "#171A2B", true), margin(0, 0, 0, 12));
        form.addView(a80); form.addView(a90); form.addView(a100);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("전체 월 결제 한도")
                .setView(form).setNegativeButton("취소", null).setPositiveButton("저장", null).create();
        dialog.setOnShowListener(v -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x -> {
            if (!store.saveGlobalLimit(sum, a80.isChecked(), a90.isChecked(), a100.isChecked())) { toast("알림 기준을 저장하지 못했습니다."); return; }
            dialog.dismiss(); checkCurrentUsageAlerts(); render(); toast("전체 한도 알림 기준을 저장했어요.");
        }));
        dialog.show();
    }

    private void openTransactionEditor(LedgerTransaction existing) { openTransactionEditor(existing, LedgerTransaction.EXPENSE, null); }

    private void openTransactionEditor(LedgerTransaction existing, String initialKind) { openTransactionEditor(existing, initialKind, null); }

    private void openTransactionEditor(LedgerTransaction existing, String initialKind, Runnable onDismiss) {
        openTransactionEditor(existing, initialKind, onDismiss, existing == null);
    }

    private void openTransactionEditor(LedgerTransaction existing, String initialKind, Runnable onDismiss, boolean createNew) {
        List<CardAccount> cards = store.cards();
        LedgerTransaction tx = existing == null ? new LedgerTransaction() : copy(existing);
        if (createNew && existing == null) tx.kind = initialKind;
        LinearLayout form = form();
        ArrayList<String> kinds = new ArrayList<>(); kinds.add("지출"); kinds.add("수입");
        Spinner kindSpinner = new Spinner(this); ArrayAdapter<String> kindAdapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, kinds);
        kindAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); kindSpinner.setAdapter(kindAdapter);
        kindSpinner.setSelection(LedgerTransaction.INCOME.equals(tx.kind) ? 1 : 0);
        EditText merchant = field("내역 이름", tx.merchant.equals("카드 결제") ? "" : tx.merchant, InputType.TYPE_CLASS_TEXT);
        EditText amount = moneyField("금액 (원, 예: 12,000)", Math.abs(tx.amount));
        EditText memo = field("메모 (선택)", tx.memo, InputType.TYPE_CLASS_TEXT);
        EditText installment = field("카드 할부 개월 수 (일시불은 1)", String.valueOf(tx.installmentMonths), InputType.TYPE_CLASS_NUMBER);
        ArrayList<String> choices = new ArrayList<>(); choices.add("현금 / 계좌");
        for (CardAccount c : cards) choices.add(c.name + (c.lastFour.isEmpty() ? "" : " · 끝 " + c.lastFour));
        Spinner cardSpinner = new Spinner(this); ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, choices);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); cardSpinner.setAdapter(adapter);
        int selected = 0; for (int i = 0; i < cards.size(); i++) if (cards.get(i).id.equals(tx.cardId)) selected = i + 1; cardSpinner.setSelection(selected);
        Button dateButton = button(CardMath.dateTime(tx.dateMillis), "#F1F2F7", "#555A70"); final long[] date = {tx.dateMillis};
        dateButton.setOnClickListener(v -> { Calendar cal = Calendar.getInstance(); cal.setTimeInMillis(date[0]); new DatePickerDialog(this, (picker, year, monthNumber, dayNumber) -> {
            cal.set(year, monthNumber, dayNumber); date[0] = cal.getTimeInMillis(); dateButton.setText(CardMath.dateTime(date[0]));
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show(); });
        addField(form, "유형", kindSpinner); addField(form, "내역 이름", merchant); addField(form, "금액", amount); addField(form, "메모 (선택)", memo);
        addField(form, "결제 수단 / 카드", cardSpinner); addField(form, "할부 개월", installment); addField(form, "거래 날짜", dateButton);
        kindSpinner.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                boolean expense = position == 0; cardSpinner.setEnabled(expense); installment.setEnabled(expense);
                if (!expense) { cardSpinner.setSelection(0); installment.setText("1"); }
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(createNew ? "수입 / 지출 등록" : "내역 수정")
                .setView(form).setNegativeButton("취소", null).setPositiveButton("저장", null)
                .setNeutralButton(createNew ? null : "삭제", null).create();
        dialog.setOnShowListener(v -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x -> {
                try {
                    boolean incomeKind = kindSpinner.getSelectedItemPosition() == 1;
                    String title = value(merchant), note = value(memo);
                    if (title.isEmpty()) throw new IllegalArgumentException("내역 이름을 입력해 주세요.");
                    long entered = moneyValue(amount); if (entered <= 0) throw new IllegalArgumentException("금액은 1원 이상 입력해 주세요.");
                    int pos = incomeKind ? 0 : cardSpinner.getSelectedItemPosition();
                    if (pos > 0 && pos > cards.size()) throw new IllegalArgumentException("사용 카드를 다시 선택해 주세요.");
                    int months = pos == 0 ? 1 : Integer.parseInt(value(installment));
                    if (months < 1 || months > 60) throw new IllegalArgumentException("할부 개월은 1–60 사이로 입력해 주세요.");
                    List<CardAccount> beforeCards = store.cards(); List<LedgerTransaction> beforeTransactions = store.transactions(); long now = System.currentTimeMillis();
                    long oldOverall = totalCardAmount(beforeCards, beforeTransactions, now);
                    java.util.HashMap<String, Long> oldAmounts = new java.util.HashMap<>();
                    for (CardAccount c : beforeCards) oldAmounts.put(c.id, CardMath.currentAmount(c, beforeTransactions, now));
                    boolean wasRefund = tx.amount < 0;
                    tx.kind = incomeKind ? LedgerTransaction.INCOME : LedgerTransaction.EXPENSE;
                    tx.merchant = title; tx.memo = note; tx.amount = incomeKind ? entered : (wasRefund ? -entered : entered);
                    tx.cardId = pos == 0 ? "" : cards.get(pos - 1).id; tx.dateMillis = date[0]; tx.installmentMonths = months;
                    if (createNew && (tx.source == null || !tx.source.startsWith("문자"))) tx.source = "수동";
                    boolean saved = createNew ? store.addTransaction(tx) : store.updateTransaction(tx);
                    if (!saved) throw new IllegalArgumentException("거래를 저장하지 못했습니다.");
                    LedgerStore updated = new LedgerStore(this); List<CardAccount> afterCards = updated.cards(); List<LedgerTransaction> afterTransactions = updated.transactions();
                    for (CardAccount c : afterCards) ThresholdNotifier.check(this, updated, c, oldAmounts.getOrDefault(c.id, 0L),
                            CardMath.currentAmount(c, afterTransactions, now), now);
                    ThresholdNotifier.checkOverall(this, updated, oldOverall, totalCardAmount(afterCards, afterTransactions, now), now);
                    dialog.dismiss(); render(); toast(incomeKind ? "수입을 저장했어요." : "지출을 저장했어요.");
                } catch (Exception e) { toast(e.getMessage() == null ? "입력값을 확인해 주세요." : e.getMessage()); }
            });
            if (!createNew) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(x -> new AlertDialog.Builder(this)
                    .setTitle("내역을 삭제할까요?").setMessage("삭제한 내역은 합계와 한도 계산에서 빠집니다.")
                    .setNegativeButton("취소", null).setPositiveButton("삭제", (d, w) -> { store.deleteTransaction(tx.id); dialog.dismiss(); render(); }).show());
        });
        if (onDismiss != null) dialog.setOnDismissListener(v -> onDismiss.run());
        dialog.show();
    }

    private void handleSharedText(String raw) { handleMessageText(raw, "문자 공유"); }

    /** Parses a card message the user shared or pasted. Strict parse first, then the lenient history parser. */
    private LedgerTransaction parseMessageText(String raw) {
        String text = RichMessageText.toPlainText(raw == null ? "" : raw.trim());
        LedgerTransaction parsed = BankNoticeParser.parse("shared-text", "", text, System.currentTimeMillis());
        if (parsed == null) parsed = BankNoticeParser.parseHistory("", text, System.currentTimeMillis(), true);
        if (parsed == null) return null;
        CardAccount matched = CardMatcher.matchRegistered(store.cards(), "", text); // 카드사 + 끝 4자리
        if (matched == null) matched = CardMatcher.match(store.cards(), "", text, true);
        if (matched != null) parsed.cardId = matched.id;
        return parsed;
    }

    private void handleMessageText(String raw, String source) {
        LedgerTransaction parsed = parseMessageText(raw);
        if (parsed == null) { toast("승인 금액이 포함된 카드 문자를 찾지 못했어요. 직접 입력해 주세요."); tab = TAB_HISTORY; render(); return; }
        parsed.source = source;
        if (CardNoticeListenerService.isDuplicate(parsed, store.transactions())) {
            toast("이미 등록된 승인 문자예요."); tab = TAB_HISTORY; render(); return;
        }
        if (parsed.amount == 0 && "USD".equals(parsed.foreignCurrency)) {
            ProgressDialog progress = new ProgressDialog(this); progress.setMessage("승인일 기준 USD/KRW 환율을 조회하고 있어요."); progress.setCancelable(false); progress.show();
            new Thread(() -> {
                try {
                    Calendar day = Calendar.getInstance(); day.setTimeInMillis(parsed.dateMillis);
                    FxRateRepository.applyUsdKrw(parsed, FxRateRepository.usdKrwForMonth(day.get(Calendar.YEAR), day.get(Calendar.MONTH)));
                } catch (Exception ignored) { }
                runOnUiThread(() -> { progress.dismiss(); openSharedEditor(parsed); });
            }, "cardfit-share-rate").start();
            return;
        }
        openSharedEditor(parsed);
    }

    /** For message apps whose share does not reach CardFit: paste the copied message text and register it. */
    private void openPasteMessage() {
        LinearLayout form = form();
        form.addView(text("문자 앱에서 승인 문자를 길게 눌러 '복사'한 뒤 아래에 붙여넣으세요. 한 번에 문자 1건씩 등록돼요.", 11, "#707589", false), margin(0, 0, 0, 8));
        EditText input = new EditText(this);
        input.setHint("예) 삼성0326승인 김*환\n80,000원 일시불\n12/10 18:16 (주)제이에이치대");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMinLines(5); input.setMaxLines(10); input.setGravity(Gravity.TOP | Gravity.START); input.setTextSize(13);
        input.setBackground(round("#F6F7FB", 12)); input.setPadding(dp(12), dp(10), dp(12), dp(10));
        form.addView(input, margin(0, 0, 0, 8));
        Button paste = button("클립보드 내용 붙여넣기", "#EEEAFE", "#6758E0");
        form.addView(paste, margin(0, 0, 0, 8));
        TextView preview = text("붙여넣으면 인식 결과가 여기에 표시돼요.", 12, "#898DA0", false);
        preview.setBackground(round("#F1F2F7", 10)); preview.setPadding(dp(12), dp(10), dp(12), dp(10));
        form.addView(preview);

        Runnable refresh = () -> {
            String raw = input.getText().toString();
            if (raw.trim().isEmpty()) { preview.setText("붙여넣으면 인식 결과가 여기에 표시돼요."); preview.setTextColor(color("#898DA0")); return; }
            LedgerTransaction t = parseMessageText(raw);
            if (t == null) { preview.setText("승인 금액을 찾지 못했어요. 문자 전체를 붙여넣었는지 확인해 주세요."); preview.setTextColor(color("#D0545F")); return; }
            CardAccount card = store.card(t.cardId);
            String amount = t.amount == 0 && t.foreignAmount != 0 ? String.format(Locale.KOREA, "USD %,.2f (원화는 환율 조회 후 확인)", Math.abs(t.foreignAmount))
                    : (t.amount < 0 ? "취소 " : "") + CardMath.won(Math.abs(t.amount));
            String dup = CardNoticeListenerService.isDuplicate(t, store.transactions()) ? "\n⚠ 이미 등록된 승인으로 보여요." : "";
            preview.setText("✔ 인식됨\n카드: " + (card == null ? "찾지 못함 (다음 화면에서 선택)" : card.name) + "\n금액: " + amount
                    + "\n가맹점: " + t.merchant + "\n일시: " + CardMath.dateTime(t.dateMillis)
                    + (t.amount < 0 ? "" : "\n할부: " + (t.installmentMonths > 1 ? t.installmentMonths + "개월" : "일시불")) + dup);
            preview.setTextColor(color("#245F4B"));
        };
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) { refresh.run(); }
        });
        paste.setOnClickListener(v -> {
            android.content.ClipboardManager clipboard = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            CharSequence clip = null;
            if (clipboard != null && clipboard.hasPrimaryClip() && clipboard.getPrimaryClip() != null && clipboard.getPrimaryClip().getItemCount() > 0)
                clip = clipboard.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (clip == null || clip.toString().trim().isEmpty()) { toast("복사된 문자가 없어요. 문자 앱에서 먼저 복사해 주세요."); return; }
            input.setText(clip.toString()); input.setSelection(input.getText().length());
        });

        android.widget.ScrollView scroll = new android.widget.ScrollView(this); scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("문자 붙여넣어 등록").setView(scroll)
                .setNegativeButton("취소", null).setPositiveButton("확인하고 등록", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(x -> {
            String raw = input.getText().toString();
            if (raw.trim().isEmpty()) { toast("문자 내용을 붙여넣어 주세요."); return; }
            if (parseMessageText(raw) == null) { toast("승인 금액을 찾지 못했어요. 직접 입력하려면 '지출 등록'을 이용해 주세요."); return; }
            dialog.dismiss();
            handleMessageText(raw, "문자 붙여넣기");
        }));
        dialog.show();
    }

    private void openSharedEditor(LedgerTransaction parsed) {
        toast(parsed.amount == 0 ? "환율을 가져오지 못했어요. 원화 금액을 입력해 주세요." : "문자 내용을 확인하고 카드와 할부 개월을 지정해 주세요.");
        // A shared message is a new transaction: open the editor in create mode so 저장 adds it.
        openTransactionEditor(parsed, LedgerTransaction.EXPENSE, null, true);
    }

    private void openListenerSettings() {
        try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); }
        catch (Exception e) { toast("기기 설정에서 ‘알림 접근’을 열어 카드핏을 허용해 주세요."); }
    }

    private void openMonthlySmsImport() {
        if (checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
            new AlertDialog.Builder(this).setTitle("문자 내역 접근")
                    .setMessage("선택한 달의 받은 문자(SMS·장문 LMS/MMS) 전체를 목록에 표시합니다. 사용자가 선택한 문자만 거래로 등록하며, 본문은 이 기기에서만 처리하고 저장하지 않습니다. 문자 읽기 권한을 허용할까요?")
                    .setNegativeButton("취소", null)
                    .setPositiveButton("권한 허용", (d, w) -> requestPermissions(new String[]{Manifest.permission.READ_SMS}, REQUEST_SMS_HISTORY)).show();
            return;
        }
        pickSmsImportMonth();
    }

    /** Import works only from registered cards with a card company and last 4 digits. */
    private boolean hasImportableCards() {
        List<CardAccount> cards = store.cards();
        if (cards.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("등록된 카드가 없어요")
                    .setMessage("문자는 등록된 카드의 카드사와 끝 4자리로 찾아서 불러와요. 카드 탭에서 카드를 먼저 등록해 주세요.")
                    .setPositiveButton("확인", null).show();
            return false;
        }
        int usable = 0;
        for (CardAccount c : cards) if (!c.issuer.trim().isEmpty() && !CardMatcher.cardFour(c).isEmpty()) usable++;
        if (usable == 0) {
            new AlertDialog.Builder(this).setTitle("카드 정보를 채워 주세요")
                    .setMessage("등록된 카드에 카드사와 끝 4자리가 모두 있어야 승인 문자를 찾을 수 있어요. 카드 탭에서 카드사와 끝 4자리를 입력해 주세요.")
                    .setPositiveButton("확인", null).show();
            return false;
        }
        return true;
    }

    /** Android 13+ blocks READ_SMS for sideloaded APKs until "제한된 설정 허용" is turned on in App info. */
    private void showSmsPermissionHelp() {
        new AlertDialog.Builder(this).setTitle("문자 읽기 권한이 막혀 있어요")
                .setMessage("APK로 직접 설치한 앱은 Android가 문자 권한을 '제한된 설정'으로 막을 수 있어요.\n\n"
                        + "1. 아래 '앱 정보 열기'를 누릅니다.\n2. 오른쪽 위 ⋮ 메뉴에서 '제한된 설정 허용'을 누릅니다.\n"
                        + "3. 권한 → SMS(문자)를 '허용'으로 바꿉니다.\n4. 카드핏으로 돌아와 다시 불러오기를 누릅니다.")
                .setNegativeButton("닫기", null)
                .setPositiveButton("앱 정보 열기", (d, w) -> {
                    try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + getPackageName()))); }
                    catch (Exception e) { toast("설정 → 애플리케이션 → 카드핏에서 권한을 허용해 주세요."); }
                }).show();
    }

    private void pickSmsImportMonth() {
        Calendar now = Calendar.getInstance();
        DatePickerDialog picker = new DatePickerDialog(this, (view, year, month, day) -> loadSmsForMonth(year, month),
                now.get(Calendar.YEAR), now.get(Calendar.MONTH), 1);
        picker.setTitle("불러올 달을 선택하세요 (일자는 무시됩니다)");
        picker.show();
    }

    private static final class RawMessage {
        final String key, address, body; final long date;
        RawMessage(String key, String address, String body, long date) {
            this.key = key; this.address = address == null ? "" : address; this.body = body == null ? "" : body; this.date = date;
        }
    }

    private static final class SmsImportCandidate {
        final LedgerTransaction transaction;
        final String address;
        final String body;
        final boolean parsed;
        final boolean approvalLike;
        boolean duplicate;
        SmsImportCandidate(LedgerTransaction transaction, String address, String body, boolean parsed, boolean approvalLike) {
            this.transaction = transaction; this.address = address == null ? "" : address;
            this.body = body == null ? "" : body; this.parsed = parsed; this.approvalLike = approvalLike;
        }
    }

    private void loadSmsForMonth(int year, int month) {
        Calendar start = Calendar.getInstance(); start.clear(); start.set(year, month, 1);
        Calendar end = (Calendar) start.clone(); end.add(Calendar.MONTH, 1);
        long from = start.getTimeInMillis(), to = end.getTimeInMillis();
        ProgressDialog progress = new ProgressDialog(this); progress.setMessage(year + "년 " + (month + 1) + "월 문자를 읽고 있어요.");
        progress.setCancelable(false); progress.show();
        List<CardAccount> registeredCards = store.cards();
        List<LedgerTransaction> existing = store.transactions();
        new Thread(() -> {
            ArrayList<RawMessage> messages = new ArrayList<>(); String error = "";
            ReadReport report = new ReadReport();
            try {
                readSmsInbox(from, to, messages);
                report.mmsStatus = readMmsInbox(from, to, messages); // 카드사 장문(LMS) 승인 문자는 MMS 테이블에 저장되는 경우가 많습니다.
                readRcsInbox(from, to, messages, report); // RCS 대화·카드 메시지: 기기가 허용할 때만 읽힙니다.
            } catch (SecurityException e) { error = "permission"; }
            catch (Exception e) { error = e.getMessage() == null ? "문자 내역을 읽지 못했어요." : e.getMessage(); }
            Collections.sort(messages, (x, y) -> Long.compare(y.date, x.date));

            ArrayList<SmsImportCandidate> candidates = new ArrayList<>();
            boolean needsFx = false;
            int otherMessages = 0;
            // The same approval can be stored twice (e.g. RCS and its SMS/MMS fallback); list it once.
            java.util.HashSet<String> seenFingerprints = new java.util.HashSet<>();
            for (RawMessage m : messages) {
                // Every card payment message is listed: registered cards are linked, others carry the card company
                // and 끝 4자리 from the message (a card is added for them when imported).
                report.count(m.key, false);
                CardAccount matched = CardMatcher.resolve(registeredCards, m.address, m.body);
                LedgerTransaction transaction = BankNoticeParser.parseHistory(m.address, m.body, m.date, true);
                boolean parsed = transaction != null;
                String detIssuer = "", detFour = "";
                if (matched == null) {
                    boolean cardLike = BankNoticeParser.isSimpleCardNotice(m.address, m.body)
                            || BankNoticeParser.isCardApprovalOrCancellation(m.address, m.body)
                            || BankNoticeParser.isMonthlyCardApprovalCandidate(m.address, m.body);
                    if (!cardLike) { otherMessages++; report.sample(m); report.mms(m, "카드 결제 아님"); continue; }
                    detIssuer = BankNoticeParser.issuer(m.body); if (detIssuer.isEmpty()) detIssuer = BankNoticeParser.issuer(m.address + "\n" + m.body);
                    detFour = BankNoticeParser.lastFour(m.body); if (detFour.isEmpty()) detFour = CardMatcher.shownFour(m.body);
                }
                report.count(m.key, true);
                report.mms(m, (matched != null ? matched.name : "미등록 " + (detIssuer.isEmpty() ? "카드" : detIssuer)) + " 일치" + (!parsed ? " · 금액 미인식" : transaction.amount == 0 && transaction.foreignAmount != 0
                        ? String.format(Locale.KOREA, " · USD %,.2f", Math.abs(transaction.foreignAmount)) : " · " + CardMath.won(Math.abs(transaction.amount))));
                if (parsed && transaction.fingerprint != null && !seenFingerprints.add(transaction.fingerprint)) continue;
                if (!parsed && !BankNoticeParser.isMonthlyCardApprovalCandidate(m.address, m.body)) { otherMessages++; continue; }
                if (transaction == null) {
                    transaction = new LedgerTransaction(); transaction.kind = LedgerTransaction.EXPENSE;
                    transaction.amount = 0; transaction.dateMillis = m.date; transaction.merchant = matched != null ? matched.name : (detIssuer.isEmpty() ? "카드" : detIssuer + "카드");
                    transaction.fingerprint = "sms-history:" + m.key;
                }
                transaction.source = "문자 내역 가져오기";
                transaction.memo = parsed ? "문자 승인 자동 등록" : "";
                transaction.cardId = matched != null ? matched.id : "";
                transaction.detectedIssuer = matched != null ? BankNoticeParser.issuer(matched.issuer) : detIssuer;
                transaction.detectedLastFour = matched != null ? CardMatcher.cardFour(matched) : detFour;
                if (parsed && "USD".equals(transaction.foreignCurrency) && transaction.amount == 0) needsFx = true;
                SmsImportCandidate candidate = new SmsImportCandidate(transaction, m.address, m.body, parsed, true);
                candidate.duplicate = parsed && CardNoticeListenerService.isDuplicate(transaction, existing);
                candidates.add(candidate);
            }
            String rateError = "";
            if (needsFx) {
                try { applyUsdRates(candidates, FxRateRepository.usdKrwForMonth(year, month)); }
                catch (Exception e) { rateError = e.getMessage() == null ? "환율 조회 실패" : e.getMessage(); }
            }
            final String readError = error, fxError = rateError; final int scanned = messages.size();
            report.cards = registeredCards;
            runOnUiThread(() -> {
                progress.dismiss();
                if ("permission".equals(readError)) { showSmsPermissionHelp(); return; }
                if (!readError.isEmpty() && candidates.isEmpty()) { toast(readError); return; }
                if (candidates.isEmpty()) {
                    String reason = scanned == 0
                            ? "선택한 달의 받은 문자가 0건입니다. 월 선택을 확인해 주세요."
                            : "선택한 달의 문자 " + scanned + "건 중 카드 승인·취소 문자를 찾지 못했어요.";
                    new AlertDialog.Builder(this).setTitle(year + "년 " + (month + 1) + "월 가져오기 결과")
                            .setMessage(reason + "\n\n" + report.summary() + "\n\n" + report.details())
                            .setPositiveButton("확인", null).show();
                    return;
                }
                showSmsCandidates(year, month, candidates, scanned, fxError, report);
            });
        }, "cardfit-sms-import").start();
    }

    private void readSmsInbox(long from, long to, List<RawMessage> out) {
        String[] columns = {"_id", "address", "body", "date"};
        try (Cursor cursor = getContentResolver().query(android.provider.Telephony.Sms.Inbox.CONTENT_URI, columns,
                "date >= ? AND date < ?", new String[]{String.valueOf(from), String.valueOf(to)}, "date DESC")) {
            if (cursor != null) while (cursor.moveToNext()) {
                out.add(new RawMessage("sms:" + cursor.getString(0), cursor.getString(1), RichMessageText.toPlainText(cursor.getString(2)), cursor.getLong(3)));
            }
        }
    }

    /** Long card notices (LMS) and "[Web발신]" multipart texts are stored as MMS; their date column is in seconds. */
    private String readMmsInbox(long from, long to, List<RawMessage> out) {
        String[] columns = {"_id", "date"};
        Cursor cursor;
        try {
            cursor = getContentResolver().query(android.net.Uri.parse("content://mms/inbox"), columns,
                    "date >= ? AND date < ?", new String[]{String.valueOf(from / 1000), String.valueOf(to / 1000)}, "date DESC");
        } catch (SecurityException e) { throw e; } catch (Exception e) { return "열 수 없음 (" + describe(e) + ")"; } // Some devices have no MMS provider.
        if (cursor == null) return "저장소 없음";
        int rows = 0, empty = 0;
        try (Cursor c = cursor) {
            while (c.moveToNext()) {
                rows++;
                String id = c.getString(0); long date = c.getLong(1) * 1000L;
                String body = RichMessageText.toPlainText(mmsText(id));
                if (body.isEmpty()) { empty++; continue; }
                out.add(new RawMessage("mms:" + id, mmsSender(id), body, date));
            }
        }
        return "이 달 " + rows + "건" + (empty > 0 ? " (글자 없는 이미지 MMS " + empty + "건 제외)" : "");
    }

    private static String describe(Throwable e) {
        String m = e.getMessage();
        return e.getClass().getSimpleName() + (m == null || m.isEmpty() ? "" : ": " + (m.length() > 120 ? m.substring(0, 120) + "…" : m));
    }

    /** What each message store returned, shown in the import result so a missing source can be diagnosed. */
    private static final class ReadReport {
        int sms, mms, rcs, smsMatched, mmsMatched, rcsMatched;
        String mmsStatus = "";
        final List<String> rcsLines = new ArrayList<>();
        boolean rcsRead;
        List<CardAccount> cards = new ArrayList<>();
        final List<String> samples = new ArrayList<>();

        /** Keeps a few unmatched messages that look like card notices, with what the matcher saw in them. */
        void sample(RawMessage m) {
            if (samples.size() >= 8) return;
            String lower = m.body.toLowerCase(Locale.KOREA);
            boolean cardLike = lower.contains("카드") || lower.contains("승인") || lower.contains("원") || lower.contains("usd")
                    || !BankNoticeParser.issuer(m.body).isEmpty();
            if (!cardLike) return;
            String preview = m.body.replaceAll("\\s+", " ").replace("[Web발신]", "").trim();
            if (preview.length() > 70) preview = preview.substring(0, 70) + "…";
            String source = m.key.substring(0, m.key.indexOf(':')).toUpperCase(Locale.ROOT);
            samples.add("[" + source + "] " + preview + "\n   → " + BankNoticeParser.explain(m.body));
        }

        /** Every MMS (LMS) read for the month, newest first, with its text and what the import made of it. */
        final List<String> mmsLines = new ArrayList<>();
        int mmsHidden;
        void mms(RawMessage m, String result) {
            if (!m.key.startsWith("mms:") && !m.key.startsWith("rcs:")) return;
            if (mmsLines.size() >= 40) { mmsHidden++; return; }
            String preview = m.body.replaceAll("\\s+", " ").replace("[Web발신]", "").trim();
            if (preview.length() > 150) preview = preview.substring(0, 150) + "…";
            String when = new SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(new java.util.Date(m.date));
            String line = "[" + m.key.substring(0, 3).toUpperCase(Locale.ROOT) + "] " + when + " · " + (m.address.isEmpty() ? "발신번호 없음" : m.address) + " · " + result + "\n   " + preview;
            if (result.startsWith("카드 불일치")) line += "\n   → " + BankNoticeParser.explain(m.body);
            mmsLines.add(line);
        }

        void count(String key, boolean matched) {
            if (key.startsWith("sms:")) { if (matched) smsMatched++; else sms++; }
            else if (key.startsWith("mms:")) { if (matched) mmsMatched++; else mms++; }
            else if (key.startsWith("rcs:")) { if (matched) rcsMatched++; else rcs++; }
        }

        String summary() {
            return "읽은 메시지: SMS " + sms + "건(카드 일치 " + smsMatched + ") · MMS " + mms + "건(카드 일치 " + mmsMatched + ") · RCS "
                    + (!rcsRead ? "읽지 못함" : rcs + "건(카드 일치 " + rcsMatched + ")");
        }

        String details() {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.KOREA);
            StringBuilder b = new StringBuilder("[읽기 진단]\n");
            b.append("· SMS: 이 달 ").append(sms).append("건\n");
            b.append("· MMS: ").append(mmsStatus).append("\n");
            b.append("· RCS 저장소:\n");
            for (String line : rcsLines) b.append("  ").append(line).append("\n");
            b.append("· 등록 카드: ");
            for (int i = 0; i < cards.size(); i++) {
                CardAccount c = cards.get(i);
                if (i > 0) b.append(", ");
                b.append(c.name).append("(").append(c.issuer.isEmpty() ? "카드사 없음" : c.issuer).append(" ").append(c.lastFour.isEmpty() ? "끝자리 없음" : c.lastFour).append(")");
            }
            if (!mmsLines.isEmpty()) {
                b.append("\n\n[이 달에 읽은 MMS(장문)·RCS ").append(mmsLines.size() + mmsHidden).append("건]\n");
                for (String line : mmsLines) b.append(line).append("\n");
                if (mmsHidden > 0) b.append("… 외 ").append(mmsHidden).append("건\n");
            }
            if (!samples.isEmpty()) {
                b.append("\n\n[카드와 일치하지 않은 카드 관련 메시지 예시]\n");
                for (String sample : samples) b.append(sample).append("\n");
                b.append("카드사와 4자리 후보가 위 등록 카드와 같아야 불러와져요. 글자가 깨져 보이면 문자 인코딩 문제예요.");
            }
            return b.toString();
        }
    }

    /**
     * Best effort for RCS "카드 메시지". Android has no public RCS store; some Samsung Messages versions
     * expose received RCS chats at content://im/chat. Column names vary, so they are looked up by name,
     * and any refusal or missing provider is ignored (the SMS/MMS results are still shown).
     */
    /**
     * Places where Samsung Messages / Android may keep RCS messages (business "알림" messages included).
     * Each is tried; refusals are only reported. complete-conversations is used only for rows that are
     * neither SMS nor MMS (those are already read from their own tables).
     */
    private static final String[] RCS_SOURCES = {"content://im/chat", "content://mms-sms/complete-conversations", "content://rcs/message"};
    private static final String[] RCS_DATE_COLUMNS = {"date", "timestamp", "date_sent", "origination_timestamp"};

    private void readRcsInbox(long from, long to, List<RawMessage> out, ReadReport report) {
        for (String source : RCS_SOURCES) report.rcsLines.add("· " + source + ": " + readRcsSource(source, from, to, out, report));
    }

    private String readRcsSource(String source, long from, long to, List<RawMessage> out, ReadReport report) {
        android.net.Uri uri = android.net.Uri.parse(source);
        boolean conversations = source.startsWith("content://mms-sms/");
        // 1) Column names differ between versions: look them up first (no rows are read).
        String dateName = null;
        try (Cursor probe = getContentResolver().query(uri, null, "0", null, null)) {
            if (probe == null) return "저장소 없음";
            for (String name : RCS_DATE_COLUMNS) if (probe.getColumnIndex(name) >= 0) { dateName = name; break; }
        }
        catch (SecurityException e) { return "접근 거부 (" + describe(e) + ")"; }
        catch (Throwable ignored) { /* Some providers refuse the probe selection; the full query below still tells. */ }
        // 2) Ask only for the selected month (the date may be stored in ms or in seconds).
        Cursor cursor = null;
        if (dateName != null) {
            String range = dateName + " >= ? AND " + dateName + " < ?";
            try {
                cursor = getContentResolver().query(uri, null, "(" + range + ") OR (" + range + ")",
                        new String[]{String.valueOf(from), String.valueOf(to), String.valueOf(from / 1000), String.valueOf(to / 1000)},
                        dateName + " DESC");
            } catch (SecurityException e) { return "접근 거부 (" + describe(e) + ")"; }
            catch (Throwable ignored) { cursor = null; }
        }
        if (cursor == null) {
            try { cursor = getContentResolver().query(uri, null, null, null, null); } // Fallback: filtered by date below.
            catch (SecurityException e) { return "접근 거부 (" + describe(e) + ")"; }
            catch (Throwable e) { return "열 수 없음 (" + describe(e) + ")"; }
        }
        if (cursor == null) return "저장소 없음";
        try (Cursor c = cursor) {
            String columns = String.join(", ", c.getColumnNames());
            if (columns.length() > 300) columns = columns.substring(0, 300) + "…";
            int body = column(c, "body", "text", "content", "message", "rcs_text");
            int address = column(c, "address", "sender", "from_address", "recipients", "rcs_sender");
            int date = column(c, RCS_DATE_COLUMNS);
            int id = column(c, "_id");
            int transport = column(c, "transport_type");
            if (date < 0) return "날짜 열이 없어 읽지 못함\n   열: " + columns;
            if (conversations && transport < 0) return "RCS 구분 열이 없어 건너뜀\n   열: " + columns;
            report.rcsRead = true;
            int rows = 0, inMonth = 0, emptyBody = 0, smsMms = 0;
            java.util.TreeMap<String, Integer> types = new java.util.TreeMap<>();
            while (c.moveToNext() && rows++ < 20000) {
                long when = c.getLong(date); if (when > 0 && when < 100_000_000_000L) when *= 1000L; // seconds → ms
                if (when < from || when >= to) continue; // Only the selected month.
                if (transport >= 0) {
                    String kind = String.valueOf(c.getString(transport)).toLowerCase(Locale.ROOT);
                    if (kind.equals("sms") || kind.equals("mms")) { smsMms++; continue; }
                    types.merge(kind, 1, Integer::sum);
                }
                inMonth++;
                String text = body >= 0 ? RichMessageText.toPlainText(c.getString(body)) : "";
                if (text == null || text.trim().isEmpty()) text = textFromAnyColumn(c);
                if (text.trim().isEmpty()) { emptyBody++; continue; }
                String key = "rcs:" + source.substring(10) + "/" + (id >= 0 ? c.getString(id) : String.valueOf(when));
                out.add(new RawMessage(key, address >= 0 ? c.getString(address) : "", text, when));
            }
            return "읽음 (이 달 RCS " + inMonth + "건" + (emptyBody > 0 ? ", 본문 비어 있음 " + emptyBody + "건" : "")
                    + (conversations ? ", SMS/MMS " + smsMms + "건 제외" + (types.isEmpty() ? "" : ", 종류 " + types) : "") + ")\n   열: " + columns;
        } catch (Throwable e) { return "읽는 중 오류 (" + describe(e) + ")"; }
    }

    /** RCS rich messages may keep their text (often JSON) in a column with another name: collect text-like columns. */
    private static String textFromAnyColumn(Cursor c) {
        ArrayList<String> pieces = new ArrayList<>();
        for (int i = 0; i < c.getColumnCount(); i++) {
            String name = c.getColumnName(i).toLowerCase(Locale.ROOT);
            if (!name.matches(".*(body|text|content|message|json|xml|payload|card|title|desc).*")) continue;
            if (name.matches(".*(_id|type|uri|url|status|count|date|time)$")) continue;
            try {
                if (c.getType(i) != Cursor.FIELD_TYPE_STRING) continue;
                String v = c.getString(i);
                if (v != null && !v.trim().isEmpty()) pieces.add(RichMessageText.toPlainText(v));
            } catch (Throwable ignored) { }
        }
        return RichMessageText.join(pieces);
    }

    private static int column(Cursor c, String... names) {
        for (String name : names) { int i = c.getColumnIndex(name); if (i >= 0) return i; }
        return -1;
    }

    private String mmsText(String id) {
        StringBuilder text = new StringBuilder();
        try (Cursor part = getContentResolver().query(android.net.Uri.parse("content://mms/part"),
                new String[]{"_id", "ct", "_data", "text", "chset"}, "mid = ?", new String[]{id}, null)) {
            if (part != null) while (part.moveToNext()) {
                String type = part.getString(1);
                if (type == null || !type.toLowerCase(Locale.ROOT).startsWith("text/plain")) continue;
                String value = part.getString(3);
                // Text kept in a file must be decoded with the part's own charset: Korean MMS is often EUC-KR.
                if ((value == null || value.trim().isEmpty()) && part.getString(2) != null) {
                    value = readMmsPart(part.getString(0), part.isNull(4) ? 0 : part.getInt(4));
                }
                if (value != null && !value.trim().isEmpty()) { if (text.length() > 0) text.append('\n'); text.append(value.trim()); }
            }
        } catch (Exception ignored) { }
        return text.toString();
    }

    private String readMmsPart(String partId, int charsetMib) {
        try (java.io.InputStream in = getContentResolver().openInputStream(android.net.Uri.parse("content://mms/part/" + partId))) {
            if (in == null) return "";
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream(); byte[] buffer = new byte[4096]; int n;
            while ((n = in.read(buffer)) != -1) bytes.write(buffer, 0, n);
            return decodeMmsText(bytes.toByteArray(), charsetMib);
        } catch (Exception e) { return ""; }
    }

    /** Decodes MMS text by its MIBenum charset; when unknown, tries UTF-8 and falls back to EUC-KR (MS949). */
    static String decodeMmsText(byte[] data, int mib) {
        String declared;
        switch (mib) {
            case 106: declared = "UTF-8"; break;
            case 36: case 38: case 2025: case 2026: declared = "MS949"; break; // KS_C_5601 / EUC-KR / CP949
            case 1000: declared = "UTF-16"; break;
            case 1013: declared = "UTF-16BE"; break;
            case 1014: declared = "UTF-16LE"; break;
            case 1015: declared = "UTF-16"; break;
            case 3: declared = "US-ASCII"; break;
            case 4: declared = "ISO-8859-1"; break;
            default: declared = null;
        }
        try {
            if (declared != null) return new String(data, declared);
            java.nio.charset.CharsetDecoder utf8 = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT).onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            return utf8.decode(java.nio.ByteBuffer.wrap(data)).toString();
        } catch (Exception notUtf8) {
            try { return new String(data, "MS949"); } catch (Exception e) { return new String(data, java.nio.charset.StandardCharsets.UTF_8); }
        }
    }

    private String mmsSender(String id) {
        try (Cursor addr = getContentResolver().query(android.net.Uri.parse("content://mms/" + id + "/addr"),
                new String[]{"address"}, "type = 137", null, null)) { // 137 = PduHeaders.FROM
            if (addr != null && addr.moveToFirst()) { String a = addr.getString(0); if (a != null && !a.contains("insert-address-token")) return a; }
        } catch (Exception ignored) { }
        return "";
    }

    private void applyUsdRates(List<SmsImportCandidate> candidates, TreeMap<String, Double> rates) {
        for (SmsImportCandidate candidate : candidates) {
            if (candidate.parsed) FxRateRepository.applyUsdKrw(candidate.transaction, rates);
        }
    }

    /** README: every message of the month is listed; recognized card approvals first and pre-selected. */
    private void showSmsCandidates(int year, int month, ArrayList<SmsImportCandidate> unsorted, int scanned, String rateError, ReadReport report) {
        ArrayList<SmsImportCandidate> candidates = new ArrayList<>(unsorted);
        Collections.sort(candidates, (x, y) -> {
            int rx = x.parsed ? 0 : (x.approvalLike ? 1 : 2), ry = y.parsed ? 0 : (y.approvalLike ? 1 : 2);
            if (rx != ry) return Integer.compare(rx, ry);
            return Long.compare(y.transaction.dateMillis, x.transaction.dateMillis);
        });
        String[] labels = new String[candidates.size()]; boolean[] checked = new boolean[candidates.size()];
        int recognized = 0;
        for (int i = 0; i < candidates.size(); i++) {
            SmsImportCandidate item = candidates.get(i); LedgerTransaction t = item.transaction; CardAccount card = store.card(t.cardId);
            String cardLabel = card != null ? card.name : (t.detectedIssuer.isEmpty() ? "카드사 미확인" : t.detectedIssuer + (t.detectedLastFour.isEmpty() ? "" : " " + t.detectedLastFour) + " (새 카드)");
            String dateLabel = new SimpleDateFormat("M/d HH:mm", Locale.KOREA).format(new java.util.Date(t.dateMillis));
            String importedLabel = item.duplicate ? " · 이미 등록됨" : "";
            String raw = item.body.replaceAll("\\s+", " ").replace("[Web발신]", "").trim(); if (raw.length() > 100) raw = raw.substring(0, 100) + "…";
            if (!item.parsed) {
                labels[i] = dateLabel + " · " + cardLabel + " · 금액 미인식(직접 입력)" + importedLabel + "\n" + raw;
                checked[i] = false;
                continue;
            }
            recognized++;
            String amountLabel = t.amount == 0 && "USD".equals(t.foreignCurrency) ? String.format(Locale.KOREA, "USD %,.2f · 환율 확인 필요", Math.abs(t.foreignAmount))
                    : (t.amount < 0 ? "취소 " : "") + CardMath.won(Math.abs(t.amount));
            String fxLabel = t.fxRate > 0 ? String.format(Locale.KOREA, " · USD %,.2f × %,.2f (%s)", Math.abs(t.foreignAmount), t.fxRate, t.fxRateDate) : "";
            labels[i] = "✔ " + dateLabel + " · " + t.merchant + " · " + amountLabel + fxLabel
                    + (t.installmentMonths > 1 ? " · " + t.installmentMonths + "개월 할부" : "") + " · " + cardLabel + importedLabel + "\n" + raw;
            checked[i] = !item.duplicate && t.amount != 0;
        }
        String title = year + "년 " + (month + 1) + "월 카드 승인 문자 " + candidates.size() + "건";
        if (!rateError.isEmpty()) toast("환율 조회 실패: " + rateError + " · 해외 승인은 원화 금액을 직접 확인해 주세요.");

        // Title row with a 전체 선택 / 전체 해제 checkbox.
        LinearLayout header = new LinearLayout(this); header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(22), dp(18), dp(22), dp(4));
        TextView titleView = text(title, 16, "#1F2430", true);
        header.addView(titleView);
        TextView subtitle = text("인식 " + recognized + "건 · 체크한 문자만 등록돼요", 12, "#6B7280", false);
        header.addView(subtitle, margin(0, 2, 0, 2));
        TextView sources = text(report.summary() + "  ›  진단 보기", 11, "#6758E0", false);
        sources.setOnClickListener(v -> new AlertDialog.Builder(this).setTitle("문자 읽기 진단")
                .setMessage(report.summary() + "\n\n" + report.details()).setPositiveButton("닫기", null).show());
        header.addView(sources, margin(0, 0, 0, 6));
        CheckBox selectAll = new CheckBox(this); selectAll.setText("전체 선택");
        header.addView(selectAll);
        boolean[] syncing = {false};
        Runnable refreshSelectAll = () -> {
            boolean all = checked.length > 0; for (boolean c : checked) if (!c) { all = false; break; }
            syncing[0] = true; selectAll.setChecked(all); selectAll.setText(all ? "전체 해제" : "전체 선택"); syncing[0] = false;
        };
        refreshSelectAll.run();
        AlertDialog[] dialogRef = new AlertDialog[1];
        selectAll.setOnCheckedChangeListener((button, isChecked) -> {
            if (syncing[0]) return;
            for (int i = 0; i < checked.length; i++) {
                checked[i] = isChecked;
                if (dialogRef[0] != null) dialogRef[0].getListView().setItemChecked(i, isChecked);
            }
            selectAll.setText(isChecked ? "전체 해제" : "전체 선택");
        });

        AlertDialog.Builder builder = new AlertDialog.Builder(this).setCustomTitle(header)
                .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> { checked[which] = isChecked; refreshSelectAll.run(); })
                .setNegativeButton("취소", null).setPositiveButton("선택 내역 가져오기", (d, w) -> {
                    int selectedCount = 0; for (boolean selected : checked) if (selected) selectedCount++;
                    if (selectedCount == 0) { toast("가져올 문자를 먼저 선택해 주세요."); return; }
                    long now = System.currentTimeMillis(); List<CardAccount> beforeCards = store.cards(); List<LedgerTransaction> beforeTx = store.transactions();
                    long oldOverall = totalCardAmount(beforeCards, beforeTx, now); java.util.HashMap<String, Long> oldAmounts = new java.util.HashMap<>();
                    for (CardAccount card : beforeCards) oldAmounts.put(card.id, CardMath.currentAmount(card, beforeTx, now));
                    int imported = 0, duplicates = 0, saveFailed = 0; ArrayList<SmsImportCandidate> manual = new ArrayList<>();
                    for (int i = 0; i < candidates.size(); i++) if (checked[i]) {
                        SmsImportCandidate item = candidates.get(i); LedgerTransaction candidate = item.transaction;
                        if (alreadyImported(candidate, store.transactions())) { duplicates++; continue; }
                        if (candidate.cardId.isEmpty() && !candidate.detectedIssuer.isEmpty() && NoticeSources.autoAddCards(this)) {
                            CardAccount added = store.autoCard(candidate.detectedIssuer, candidate.detectedLastFour); // 등록 안 된 카드 → 자동 추가
                            if (added != null) candidate.cardId = added.id;
                        }
                        // Unrecognized text, a USD amount without a rate, or an unassigned card → confirm in the editor.
                        if (!item.parsed || candidate.amount == 0 || (candidate.cardId.isEmpty() && !store.cards().isEmpty())) { manual.add(item); continue; }
                        if (store.addTransaction(candidate)) imported++; else saveFailed++;
                    }
                    LedgerStore updated = new LedgerStore(this); store = updated; List<LedgerTransaction> afterTx = updated.transactions();
                    for (CardAccount card : updated.cards()) ThresholdNotifier.check(this, updated, card, oldAmounts.getOrDefault(card.id, 0L), CardMath.currentAmount(card, afterTx, now), now);
                    ThresholdNotifier.checkOverall(this, updated, oldOverall, totalCardAmount(updated.cards(), afterTx, now), now);
                    render();
                    String summary = "선택 " + selectedCount + "건 · 자동 등록 " + imported + "건" + (manual.size() > 0 ? " · 확인 필요 " + manual.size() + "건" : "") + (duplicates > 0 ? " · 중복 " + duplicates + "건" : "") + (saveFailed > 0 ? " · 저장 실패 " + saveFailed + "건" : "");
                    toast(summary);
                    if (!manual.isEmpty()) editManualSmsCandidates(manual, 0);
                });
        dialogRef[0] = builder.create(); dialogRef[0].show();
    }

    private void editManualSmsCandidates(ArrayList<SmsImportCandidate> items, int index) {
        if (index >= items.size()) { render(); return; }
        SmsImportCandidate item = items.get(index);
        String reason = !item.parsed ? "금액을 인식하지 못한 문자예요." : item.transaction.amount == 0 ? "원화 금액(환율)을 확인해 주세요." : "사용한 카드를 선택해 주세요.";
        new AlertDialog.Builder(this).setTitle("문자 내용 확인 (" + (index + 1) + "/" + items.size() + ")")
                .setMessage(reason + "\n\n" + item.address + "\n" + CardMath.dateTime(item.transaction.dateMillis) + "\n\n" + item.body)
                .setNegativeButton("건너뛰기", (d, w) -> editManualSmsCandidates(items, index + 1))
                .setPositiveButton("내역 확인·수정", (d, w) -> {
                    item.transaction.source = "문자 내역 가져오기";
                    if (!item.parsed) item.transaction.memo = "";
                    if (item.transaction.merchant == null || item.transaction.merchant.isEmpty()) item.transaction.merchant = "문자 내역";
                    openTransactionEditor(item.transaction, LedgerTransaction.EXPENSE, () -> editManualSmsCandidates(items, index + 1), true);
                }).show();
    }

    private boolean alreadyImported(LedgerTransaction candidate, List<LedgerTransaction> existing) {
        return CardNoticeListenerService.isDuplicate(candidate, existing);
    }

    private String enabledSourcesLabel() {
        ArrayList<String> on = new ArrayList<>();
        if (NoticeSources.enabled(this, NoticeSources.SMS)) on.add("문자");
        if (NoticeSources.enabled(this, NoticeSources.KAKAO)) on.add("카톡");
        if (NoticeSources.enabled(this, NoticeSources.CARD_APP)) on.add("카드사 앱");
        if (NoticeSources.enabled(this, NoticeSources.OTHER)) on.add("기타 앱");
        return on.isEmpty() ? "선택한 앱 없음 ·" : android.text.TextUtils.join("·", on);
    }

    private boolean isListenerEnabled() {
        String enabled = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        String component = new ComponentName(this, CardNoticeListenerService.class).flattenToString();
        return enabled != null && enabled.contains(component);
    }

    private boolean notificationsEnabled() {
        return Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && !notificationsEnabled()) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
        else toast("카드 한도 도달 알림이 켜져 있어요.");
    }

    // ------------------------------------------------------------------ 엑셀로 등록

    private void openExcelImport() {
        new AlertDialog.Builder(this).setTitle("엑셀로 등록")
                .setMessage("엑셀(.xlsx) 또는 CSV 파일의 첫 번째 시트를 읽어요.\n\n열 순서: 카드사 · 사용일자 · 가맹점 · 금액 · 할부여부\n"
                        + "· 할부여부에 숫자가 있으면 그 개월 수의 할부, 비어 있거나 0·1·일시불이면 일시불이에요.\n"
                        + "· 첫 행이 제목(카드사, 사용일자 …)이면 제목으로 열을 찾아요.\n· 금액이 음수(-3,000)면 취소로 등록돼요.\n"
                        + "· 등록 안 된 카드사는 카드로 자동 추가돼요.\n· 예전 .xls 파일은 .xlsx 또는 CSV로 저장해서 올려 주세요.")
                .setNegativeButton("취소", null)
                .setPositiveButton("파일 선택", (d, w) -> {
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                    pick.addCategory(Intent.CATEGORY_OPENABLE); pick.setType("*/*");
                    pick.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.ms-excel",
                            "text/csv", "text/comma-separated-values", "text/plain", "application/octet-stream"});
                    try { startActivityForResult(pick, REQUEST_EXCEL); }
                    catch (Exception e) { toast("파일을 고를 수 있는 앱이 없어요."); }
                }).show();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_EXCEL || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        android.net.Uri uri = data.getData();
        ProgressDialog progress = ProgressDialog.show(this, "엑셀 읽는 중", "잠시만 기다려 주세요…", true, false);
        new Thread(() -> {
            ExcelImporter.Result result;
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) { result = ExcelImporter.read(in, uri.getLastPathSegment()); }
            catch (Exception e) { result = new ExcelImporter.Result(); result.error = "파일을 열지 못했어요: " + e.getMessage(); }
            ExcelImporter.Result done = result;
            runOnUiThread(() -> { progress.dismiss(); showExcelRows(done); });
        }, "cardfit-excel").start();
    }

    private void showExcelRows(ExcelImporter.Result result) {
        if (!result.error.isEmpty()) { new AlertDialog.Builder(this).setTitle("엑셀로 등록").setMessage(result.error).setPositiveButton("확인", null).show(); return; }
        List<CardAccount> cards = store.cards(); List<LedgerTransaction> existing = store.transactions();
        ArrayList<LedgerTransaction> items = new ArrayList<>(); ArrayList<String> labels = new ArrayList<>(); ArrayList<Boolean> checks = new ArrayList<>();
        int errors = 0;
        for (ExcelImporter.Row row : result.rows) {
            if (!row.ok()) { errors++; continue; }
            LedgerTransaction t = new LedgerTransaction();
            t.kind = LedgerTransaction.EXPENSE; t.amount = row.amount; t.installmentMonths = row.installmentMonths;
            Calendar c = Calendar.getInstance(); c.setTimeInMillis(row.dateMillis);
            if (row.dateOnly) { c.set(Calendar.HOUR_OF_DAY, 12); c.set(Calendar.MINUTE, 0); } // 날짜만 있으면 정오로
            t.dateMillis = c.getTimeInMillis();
            t.merchant = row.merchant; t.source = "엑셀 가져오기"; t.memo = "엑셀 등록 · " + row.rawIssuer;
            t.detectedIssuer = row.issuer;
            t.fingerprint = "excel:" + row.issuer + "|" + new SimpleDateFormat("yyyyMMddHHmm", Locale.KOREA).format(new java.util.Date(t.dateMillis)) + "|" + row.amount + "|" + row.merchant + "|" + row.installmentMonths;
            ArrayList<CardAccount> same = new ArrayList<>();
            for (CardAccount card : cards) if (CardMatcher.sameIssuer(card.issuer, row.issuer)) same.add(card);
            if (same.size() == 1) t.cardId = same.get(0).id;
            boolean duplicate = false;
            for (LedgerTransaction e : existing) {
                if (t.fingerprint.equals(e.fingerprint)) { duplicate = true; break; }
                if (e.amount != t.amount || !sameDay(e.dateMillis, t.dateMillis)) continue;
                CardAccount ec = store.card(e.cardId);
                boolean sameCard = (!t.cardId.isEmpty() && t.cardId.equals(e.cardId))
                        || (ec != null && CardMatcher.sameIssuer(ec.issuer, row.issuer)) || row.issuer.equals(e.detectedIssuer);
                if (sameCard) { duplicate = true; break; }
            }
            String cardLabel = same.size() == 1 ? same.get(0).name : same.isEmpty() ? row.issuer + " (새 카드)" : row.issuer + " (카드 선택)";
            labels.add((duplicate ? "· " : "✔ ") + new SimpleDateFormat("M/d", Locale.KOREA).format(new java.util.Date(t.dateMillis))
                    + (row.dateOnly ? "" : " " + new SimpleDateFormat("HH:mm", Locale.KOREA).format(new java.util.Date(t.dateMillis)))
                    + " · " + t.merchant + " · " + (t.amount < 0 ? "취소 " : "") + CardMath.won(Math.abs(t.amount))
                    + (t.installmentMonths > 1 ? " · " + t.installmentMonths + "개월 할부" : " · 일시불") + "\n" + cardLabel + (duplicate ? " · 이미 등록된 것 같아요" : ""));
            items.add(t); checks.add(!duplicate);
        }
        if (items.isEmpty()) {
            new AlertDialog.Builder(this).setTitle("엑셀로 등록").setMessage("등록할 수 있는 행이 없어요." + (errors > 0 ? " (읽지 못한 행 " + errors + "개)" : "")).setPositiveButton("확인", null).show();
            return;
        }
        boolean[] checked = new boolean[items.size()]; for (int i = 0; i < checked.length; i++) checked[i] = checks.get(i);
        LinearLayout header = new LinearLayout(this); header.setOrientation(LinearLayout.VERTICAL); header.setPadding(dp(22), dp(18), dp(22), dp(4));
        header.addView(text("엑셀에서 " + items.size() + "건을 찾았어요", 16, "#1F2430", true));
        header.addView(text("체크한 행만 등록돼요" + (errors > 0 ? " · 날짜/금액을 읽지 못한 " + errors + "행 제외" : "") + (result.skipped > 0 ? " · 합계·빈 행 " + result.skipped + "개 제외" : ""), 12, "#6B7280", false), margin(0, 2, 0, 4));
        CheckBox selectAll = check("전체 선택", false); header.addView(selectAll);
        AlertDialog[] ref = new AlertDialog[1]; boolean[] syncing = {false};
        Runnable refresh = () -> { boolean all = true; for (boolean b : checked) all &= b; syncing[0] = true; selectAll.setChecked(all); syncing[0] = false; };
        refresh.run();
        selectAll.setOnCheckedChangeListener((b, on) -> {
            if (syncing[0]) return;
            for (int i = 0; i < checked.length; i++) { checked[i] = on; if (ref[0] != null) ref[0].getListView().setItemChecked(i, on); }
        });
        ref[0] = new AlertDialog.Builder(this).setCustomTitle(header)
                .setMultiChoiceItems(labels.toArray(new String[0]), checked, (d, which, on) -> { checked[which] = on; refresh.run(); })
                .setNegativeButton("취소", null)
                .setPositiveButton("선택 등록", (d, w) -> {
                    ArrayList<LedgerTransaction> chosen = new ArrayList<>();
                    for (int i = 0; i < checked.length; i++) if (checked[i]) chosen.add(items.get(i));
                    if (chosen.isEmpty()) { toast("등록할 행을 선택해 주세요."); return; }
                    java.util.LinkedHashSet<String> ambiguous = new java.util.LinkedHashSet<>();
                    for (LedgerTransaction t : chosen) if (t.cardId.isEmpty() && cardsOfIssuer(t.detectedIssuer).size() > 1) ambiguous.add(t.detectedIssuer);
                    finishExcelImport(chosen, new ArrayList<>(ambiguous), new java.util.HashMap<>());
                }).create();
        ref[0].show();
    }

    private List<CardAccount> cardsOfIssuer(String issuer) {
        ArrayList<CardAccount> out = new ArrayList<>();
        for (CardAccount c : store.cards()) if (CardMatcher.sameIssuer(c.issuer, issuer)) out.add(c);
        return out;
    }

    /** Asks which card to use for each card company that has several registered cards, then saves. */
    private void finishExcelImport(List<LedgerTransaction> chosen, List<String> ambiguous, java.util.HashMap<String, String> picked) {
        if (!ambiguous.isEmpty()) {
            String issuer = ambiguous.remove(0);
            List<CardAccount> options = cardsOfIssuer(issuer);
            String[] names = new String[options.size()];
            for (int i = 0; i < names.length; i++) names[i] = options.get(i).name + (options.get(i).lastFour.isEmpty() ? "" : " · 끝 " + options.get(i).lastFour);
            new AlertDialog.Builder(this).setTitle(issuer + " 카드가 여러 장이에요. 어느 카드로 등록할까요?")
                    .setItems(names, (d, which) -> { picked.put(issuer, options.get(which).id); finishExcelImport(chosen, ambiguous, picked); })
                    .setNegativeButton("취소", null).show();
            return;
        }
        int saved = 0, duplicate = 0, added = 0;
        int cardsBefore = store.cards().size();
        for (LedgerTransaction t : chosen) {
            if (t.cardId.isEmpty() && picked.containsKey(t.detectedIssuer)) t.cardId = picked.get(t.detectedIssuer);
            if (t.cardId.isEmpty() && !t.detectedIssuer.isEmpty() && BankNoticeParser.issuer(t.detectedIssuer).length() > 0) {
                CardAccount card = store.autoCard(t.detectedIssuer, ""); // 등록 안 된 카드사 → 카드 자동 추가
                if (card != null) t.cardId = card.id;
            }
            if (store.addTransaction(t)) saved++; else duplicate++;
        }
        added = Math.max(0, store.cards().size() - cardsBefore);
        store = new LedgerStore(this); checkCurrentUsageAlerts(); render();
        toast("엑셀 " + saved + "건 등록" + (added > 0 ? " · 카드 " + added + "장 자동 추가" : "") + (duplicate > 0 ? " · 중복 " + duplicate + "건 제외" : ""));
    }

    private static boolean sameDay(long a, long b) {
        Calendar x = Calendar.getInstance(); x.setTimeInMillis(a); Calendar y = Calendar.getInstance(); y.setTimeInMillis(b);
        return x.get(Calendar.YEAR) == y.get(Calendar.YEAR) && x.get(Calendar.DAY_OF_YEAR) == y.get(Calendar.DAY_OF_YEAR);
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_NOTIFICATIONS) { store = new LedgerStore(this); checkCurrentUsageAlerts(); render(); }
        else if (requestCode == REQUEST_SMS_HISTORY) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) pickSmsImportMonth();
            else if (!shouldShowRequestPermissionRationale(Manifest.permission.READ_SMS)) showSmsPermissionHelp();
            else toast("문자 권한이 없어 월별 내역을 가져오지 못했어요.");
        }
    }

    private CardAccount copy(CardAccount c) {
        CardAccount n = new CardAccount(); n.id = c.id; n.issuer = c.issuer; n.name = c.name; n.lastFour = c.lastFour; n.smsSender = c.smsSender; n.monthlyLimit = c.monthlyLimit; n.autoCreated = c.autoCreated;
        n.periodStartDay = c.periodStartDay; n.periodEndDay = c.periodEndDay; n.paymentDay = c.paymentDay; n.alert80 = c.alert80; n.alert90 = c.alert90; n.alert100 = c.alert100; return n;
    }
    private LedgerTransaction copy(LedgerTransaction t) {
        LedgerTransaction n = new LedgerTransaction(); n.id = t.id; n.cardId = t.cardId; n.merchant = t.merchant; n.amount = t.amount; n.dateMillis = t.dateMillis;
        n.memo = t.memo; n.kind = t.kind; n.installmentMonths = t.installmentMonths; n.source = t.source; n.fingerprint = t.fingerprint;
        n.foreignCurrency = t.foreignCurrency; n.foreignAmount = t.foreignAmount; n.fxRate = t.fxRate; n.fxRateDate = t.fxRateDate;
        n.detectedIssuer = t.detectedIssuer; n.detectedLastFour = t.detectedLastFour; n.reviewed = t.reviewed; return n;
    }

    private int day(EditText field, String label) {
        int d = Integer.parseInt(value(field)); if (d < 1 || d > 31) throw new IllegalArgumentException(label + "은 1–31 사이로 입력해 주세요."); return d;
    }
    private String value(EditText e) { return e.getText().toString().trim(); }
    /** Number field that shows thousands separators while typing (1,000,000). */
    private EditText moneyField(String hint, long amount) {
        EditText e = field(hint, amount > 0 ? java.text.NumberFormat.getNumberInstance(Locale.KOREA).format(amount) : "", InputType.TYPE_CLASS_NUMBER);
        e.setKeyListener(android.text.method.DigitsKeyListener.getInstance("0123456789,"));
        e.addTextChangedListener(new android.text.TextWatcher() {
            boolean editing;
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void afterTextChanged(android.text.Editable text) {
                if (editing) return;
                String digits = text.toString().replaceAll("[^0-9]", "");
                if (digits.length() > 13) digits = digits.substring(0, 13);
                String formatted = digits.isEmpty() ? "" : java.text.NumberFormat.getNumberInstance(Locale.KOREA).format(Long.parseLong(digits));
                if (formatted.equals(text.toString())) return;
                // Keep the cursor after the same number of digits it was after before formatting.
                int cursor = e.getSelectionEnd(); int digitsBefore = 0;
                for (int i = 0; i < Math.min(cursor, text.length()); i++) if (Character.isDigit(text.charAt(i))) digitsBefore++;
                editing = true; text.replace(0, text.length(), formatted); editing = false;
                int pos = 0, seen = 0;
                while (pos < formatted.length() && seen < digitsBefore) { if (Character.isDigit(formatted.charAt(pos))) seen++; pos++; }
                e.setSelection(Math.min(pos, formatted.length()));
            }
        });
        return e;
    }

    private long moneyValue(EditText e) {
        String digits = value(e).replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 0;
        return Long.parseLong(digits);
    }

    private EditText field(String hint, String value, int inputType) {
        EditText e = new EditText(this); e.setSingleLine(true); e.setHint(hint); e.setText(value); e.setInputType(inputType); e.setTextSize(14);
        e.setPadding(dp(12), dp(8), dp(12), dp(8)); e.setBackground(round("#F5F6FA", 11)); return e;
    }
    private CheckBox check(String label, boolean checked) { CheckBox c = new CheckBox(this); c.setText(label); c.setTextSize(12); c.setTextColor(color("#44485C")); c.setChecked(checked); return c; }
    private LinearLayout form() { LinearLayout f = new LinearLayout(this); f.setOrientation(LinearLayout.VERTICAL); f.setPadding(dp(20), dp(4), dp(20), dp(15)); return f; }
    private void addField(LinearLayout form, String label, View input) {
        form.addView(text(label, 11, "#707589", true), margin(0, 7, 0, 4)); form.addView(input, new LinearLayout.LayoutParams(-1, dp(47)));
    }
    private LinearLayout horizontal() { LinearLayout row = new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); return row; }
    private LinearLayout panel(int background, int radius) { LinearLayout v = new LinearLayout(this); v.setBackground(round(background, radius)); v.setElevation(dp(2)); return v; }
    private LinearLayout panel(String background, int radius) { return panel(color(background), radius); }
    private GradientDrawable round(int background, int radius) { GradientDrawable d = new GradientDrawable(); d.setColor(background); d.setCornerRadius(dp(radius)); return d; }
    private GradientDrawable round(String background, int radius) { return round(color(background), radius); }
    private TextView text(String value, int size, int textColor, boolean bold) {
        TextView t = new TextView(this); t.setText(value); t.setTextSize(size); t.setTextColor(textColor); t.setTypeface(Typeface.DEFAULT, bold ? Typeface.BOLD : Typeface.NORMAL); t.setGravity(Gravity.CENTER_VERTICAL); return t;
    }
    private TextView text(String value, int size, String textColor, boolean bold) { return text(value, size, color(textColor), bold); }
    private Button button(String label, String bg, String fg) {
        Button b = new Button(this); b.setText(label); b.setTextSize(11); b.setAllCaps(false); b.setMinHeight(dp(36)); b.setMinimumHeight(dp(36));
        b.setPadding(dp(10), 0, dp(10), 0); b.setTextColor(fg.startsWith("#") ? color(fg) : Color.WHITE); b.setBackground(round(bg, 12)); return b;
    }
    private void toast(String message) { if (message != null && !message.isEmpty()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private int color(String hex) { return Color.parseColor(hex); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private LinearLayout.LayoutParams margin(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2); p.setMargins(dp(left), dp(top), dp(right), dp(bottom)); return p;
    }

    // ------------------------------------------------------------------ card visuals

    /** Gradient for a card company (generic palette, not brand artwork). */
    private int[] cardColors(String issuerText) {
        String k = BankNoticeParser.issuer(issuerText == null ? "" : issuerText);
        if (k.isEmpty()) k = issuerText == null ? "" : issuerText;
        switch (k) {
            case "KB국민": return new int[]{color("#5B4E3C"), color("#A88B5C")};
            case "신한": return new int[]{color("#1E3C8C"), color("#3D6BE0")};
            case "현대": return new int[]{color("#1C1C22"), color("#4A4A55")};
            case "삼성": return new int[]{color("#123A8F"), color("#2C7BE5")};
            case "롯데": return new int[]{color("#B3122E"), color("#E8475F")};
            case "우리": return new int[]{color("#0B5CA8"), color("#36A3E0")};
            case "하나": return new int[]{color("#00796B"), color("#27B39B")};
            case "농협": return new int[]{color("#1F7A3A"), color("#5DBB63")};
            case "BC": return new int[]{color("#C2272D"), color("#F06A5B")};
            case "카카오뱅크": return new int[]{color("#3A3328"), color("#E6C200")};
            case "토스뱅크": return new int[]{color("#1B2B4B"), color("#3182F6")};
            case "IBK기업": return new int[]{color("#0D4C92"), color("#3C8DDB")};
            case "씨티": return new int[]{color("#0B3D91"), color("#1E88E5")};
            default:
                int[][] palette = {{color("#4B3FB8"), color("#8A7CF0")}, {color("#2E3A59"), color("#5B6B94")}, {color("#7A3E9D"), color("#C17BE0")}, {color("#0F6E7A"), color("#2CB3B8")}};
                return palette[Math.abs(k.hashCode()) % palette.length];
        }
    }

    private GradientDrawable gradient(int[] colors, int radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR, colors); d.setCornerRadius(dp(radius)); return d;
    }

    /** Small card-shaped badge (issuer colors, short name) used in list rows. */
    private TextView miniCard(String issuerText, String label) {
        TextView v = text(label, 9, Color.WHITE, true); v.setGravity(Gravity.CENTER);
        v.setBackground(gradient(cardColors(issuerText), 7)); v.setElevation(dp(1));
        return v;
    }

    /** "•••• 1234" / "•••• 1*3*" */
    private String maskedNumber(CardAccount c) {
        String f = CardMatcher.cardFour(c); if (f.isEmpty()) f = c.lastFour == null ? "" : c.lastFour;
        return "••••  ••••  ••••  " + (f.isEmpty() ? "••••" : f);
    }

    /**
     * Credit-card shaped face: issuer gradient, chip, masked number, card name, amount and limit usage.
     * @param caption line under the amount (period / payment date)
     */
    private LinearLayout cardFace(CardAccount c, String topRight, long amount, String caption, int pct) {
        LinearLayout face = new LinearLayout(this); face.setOrientation(LinearLayout.VERTICAL);
        face.setBackground(gradient(cardColors(c.issuer), 18)); face.setElevation(dp(4));
        face.setPadding(dp(18), dp(15), dp(18), dp(15));
        LinearLayout top = horizontal(); top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(text(c.issuer.isEmpty() ? "CARD" : c.issuer, 12, 0xE6FFFFFF, true), new LinearLayout.LayoutParams(0, -2, 1));
        if (c.autoCreated) {
            TextView auto = text("자동 추가 · 한도 설정 필요", 9, Color.WHITE, true); auto.setPadding(dp(7), dp(3), dp(7), dp(3));
            auto.setBackground(round(0x40FFFFFF, 10)); top.addView(auto);
        } else if (topRight != null && !topRight.isEmpty()) {
            TextView tr = text(topRight, 9, Color.WHITE, true); tr.setPadding(dp(8), dp(3), dp(8), dp(3));
            tr.setBackground(round(0x33FFFFFF, 10)); top.addView(tr);
        }
        face.addView(top);
        View chip = new View(this);
        GradientDrawable chipBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{color("#F6D98B"), color("#C9A24B")});
        chipBg.setCornerRadius(dp(5)); chip.setBackground(chipBg);
        face.addView(chip, sized(dp(34), dp(25), 0, dp(12), 0, dp(8)));
        TextView number = text(maskedNumber(c), 12, 0xCCFFFFFF, false); number.setLetterSpacing(0.08f);
        face.addView(number);
        LinearLayout bottom = horizontal(); bottom.setGravity(Gravity.BOTTOM);
        LinearLayout left = new LinearLayout(this); left.setOrientation(LinearLayout.VERTICAL);
        left.addView(text(c.name, 11, 0xCCFFFFFF, false));
        left.addView(text(CardMath.won(amount), 21, Color.WHITE, true), margin(0, 2, 0, 0));
        bottom.addView(left, new LinearLayout.LayoutParams(0, -2, 1));
        TextView pctView = text(c.monthlyLimit > 0 ? pct + "%" : "한도 미설정", c.monthlyLimit > 0 ? 18 : 10, pct >= 90 ? color("#FFD27A") : Color.WHITE, true);
        bottom.addView(pctView);
        face.addView(bottom, margin(0, 10, 0, 0));
        if (c.monthlyLimit > 0) {
            ProgressBar meter = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal); meter.setMax(100); meter.setProgress(Math.min(100, pct));
            meter.setProgressTintList(android.content.res.ColorStateList.valueOf(pct >= 100 ? color("#FF8A8A") : pct >= 80 ? color("#FFD27A") : Color.WHITE));
            meter.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x40FFFFFF));
            face.addView(meter, margin(0, 6, 0, 2));
        }
        if (caption != null && !caption.isEmpty()) face.addView(text(caption, 10, 0xD9FFFFFF, false), margin(0, 4, 0, 0));
        return face;
    }

    private LinearLayout.LayoutParams sized(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h); p.setMargins(l, t, r, b); return p;
    }

    /** Date header in the 내역 list: "12월 13일 (일)" with that day's spending. */
    private View dayHeader(long millis, long spent) {
        LinearLayout row = horizontal(); row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(4), dp(10), dp(4), dp(4));
        row.addView(text(new SimpleDateFormat("M월 d일 (E)", Locale.KOREA).format(new java.util.Date(millis)), 12, "#4A4E66", true), new LinearLayout.LayoutParams(0, -2, 1));
        if (spent != 0) row.addView(text((spent > 0 ? "−" : "+") + CardMath.won(Math.abs(spent)), 11, "#898DA0", true));
        return row;
    }

    private String shortIssuer(String s) {
        if (s == null || s.isEmpty()) return "카드";
        String k = BankNoticeParser.issuer(s); if (k.isEmpty()) k = s;
        switch (k) {
            case "KB국민": return "KB"; case "IBK기업": return "IBK"; case "카카오뱅크": return "카카오"; case "토스뱅크": return "토스";
            case "SC제일": return "SC"; default: return k.length() > 3 ? k.substring(0, 3) : k;
        }
    }
}
