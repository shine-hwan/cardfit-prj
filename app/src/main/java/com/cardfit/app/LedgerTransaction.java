package com.cardfit.app;

import org.json.JSONObject;
import java.util.UUID;

public final class LedgerTransaction {
    public static final String EXPENSE = "expense";
    public static final String INCOME = "income";
    public String id = UUID.randomUUID().toString();
    public String cardId = "";
    public String merchant = "카드 결제";
    public String memo = "";
    public String kind = EXPENSE;
    public long amount = 0;
    public long dateMillis = System.currentTimeMillis();
    public int installmentMonths = 1;
    public String source = "수동";
    public String fingerprint = "";
    public String foreignCurrency = "";
    public double foreignAmount = 0;
    public double fxRate = 0;
    public String fxRateDate = "";
    /** Card company / last 4 digits read from the notice; kept so an unregistered card can be registered later. */
    public String detectedIssuer = "";
    public String detectedLastFour = "";
    /** false for an automatic registration the user has not looked at yet (shown in the 확인 list at app start). */
    public boolean reviewed = true;

    public static final String SOURCE_SMS_AUTO = "문자 자동";
    public static final String SOURCE_KAKAO_AUTO = "카톡 자동";
    public static final String SOURCE_APP_AUTO = "앱알림 자동";

    /** Registered automatically from a notification (문자 / 카톡 / 앱 알림). */
    public boolean isAutoRegistered() { return source != null && source.endsWith(" 자동"); }

    /** Automatically captured approval whose card is not (yet) registered. */
    public boolean isUnregisteredCard() { return cardId.isEmpty() && (!detectedIssuer.isEmpty() || isAutoRegistered()); }

    /** Groups unregistered approvals of the same card: "삼성|1234" (last 4 may be empty). */
    public String unregisteredKey() { return detectedIssuer + "|" + detectedLastFour; }

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", id); o.put("card", cardId); o.put("merchant", merchant); o.put("memo", memo); o.put("kind", kind); o.put("amount", amount);
        o.put("date", dateMillis); o.put("months", installmentMonths); o.put("source", source); o.put("fingerprint", fingerprint);
        o.put("foreignCurrency", foreignCurrency); o.put("foreignAmount", foreignAmount); o.put("fxRate", fxRate); o.put("fxRateDate", fxRateDate);
        o.put("detIssuer", detectedIssuer); o.put("detLast4", detectedLastFour); o.put("reviewed", reviewed);
        return o;
    }

    public static LedgerTransaction fromJson(JSONObject o) {
        LedgerTransaction t = new LedgerTransaction();
        t.id = o.optString("id", t.id); t.cardId = o.optString("card", ""); t.merchant = o.optString("merchant", "카드 결제");
        t.memo = o.optString("memo", t.merchant); t.kind = o.optString("kind", EXPENSE);
        t.amount = o.optLong("amount", 0); t.dateMillis = o.optLong("date", System.currentTimeMillis());
        t.installmentMonths = Math.max(1, o.optInt("months", 1)); t.source = o.optString("source", "수동");
        t.fingerprint = o.optString("fingerprint", "");
        t.foreignCurrency = o.optString("foreignCurrency", ""); t.foreignAmount = o.optDouble("foreignAmount", 0);
        t.fxRate = o.optDouble("fxRate", 0); t.fxRateDate = o.optString("fxRateDate", "");
        t.detectedIssuer = o.optString("detIssuer", ""); t.detectedLastFour = o.optString("detLast4", "");
        t.reviewed = o.optBoolean("reviewed", true);
        return t;
    }
}
