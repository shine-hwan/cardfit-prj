package com.cardfit.app;

import org.json.JSONObject;
import java.util.UUID;

public final class CardAccount {
    public String id = UUID.randomUUID().toString();
    public String issuer = "";
    public String name = "";
    public String lastFour = "";
    public String smsSender = "";
    public long monthlyLimit = 0;
    public int periodStartDay = 1;
    public int periodEndDay = 31;
    public int paymentDay = 14;
    public boolean alert80 = true;
    public boolean alert90 = true;
    public boolean alert100 = true;
    /** Added automatically from a notice of an unregistered card (limit not set yet); cleared when the user saves it. */
    public boolean autoCreated = false;

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", id); o.put("issuer", issuer); o.put("name", name); o.put("lastFour", lastFour); o.put("smsSender", smsSender);
        o.put("limit", monthlyLimit); o.put("start", periodStartDay); o.put("end", periodEndDay);
        o.put("payment", paymentDay); o.put("a80", alert80); o.put("a90", alert90); o.put("a100", alert100);
        o.put("auto", autoCreated);
        return o;
    }

    public static CardAccount fromJson(JSONObject o) {
        CardAccount c = new CardAccount();
        c.id = o.optString("id", c.id); c.issuer = o.optString("issuer", ""); c.name = o.optString("name", "");
        c.lastFour = o.optString("lastFour", ""); c.smsSender = o.optString("smsSender", ""); c.monthlyLimit = o.optLong("limit", 0);
        c.periodStartDay = o.optInt("start", 1); c.periodEndDay = o.optInt("end", 31); c.paymentDay = o.optInt("payment", 14);
        c.alert80 = o.optBoolean("a80", true); c.alert90 = o.optBoolean("a90", true); c.alert100 = o.optBoolean("a100", true);
        c.autoCreated = o.optBoolean("auto", false);
        return c;
    }
}
