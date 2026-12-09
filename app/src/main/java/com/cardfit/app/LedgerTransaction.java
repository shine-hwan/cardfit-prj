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

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", id); o.put("card", cardId); o.put("merchant", merchant); o.put("memo", memo); o.put("kind", kind); o.put("amount", amount);
        o.put("date", dateMillis); o.put("months", installmentMonths); o.put("source", source); o.put("fingerprint", fingerprint);
        o.put("foreignCurrency", foreignCurrency); o.put("foreignAmount", foreignAmount); o.put("fxRate", fxRate); o.put("fxRateDate", fxRateDate);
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
        return t;
    }
}
