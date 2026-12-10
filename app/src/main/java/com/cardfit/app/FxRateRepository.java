package com.cardfit.app;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Map;
import java.util.TreeMap;
import java.util.Locale;
import java.util.Date;

/** Downloads public USD/KRW reference rates for a month; no transaction details are sent. */
public final class FxRateRepository {
    private FxRateRepository() {}

    public static TreeMap<String, Double> usdKrwForMonth(int year, int month) throws Exception {
        Calendar from = Calendar.getInstance(); from.clear(); from.set(year, month, 1); from.add(Calendar.DAY_OF_MONTH, -7);
        Calendar to = Calendar.getInstance(); to.clear(); to.set(year, month, 1); to.add(Calendar.MONTH, 1); to.add(Calendar.DAY_OF_MONTH, -1);
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
        String url = "https://api.frankfurter.dev/v2/rates?base=USD&quotes=KRW&from=" + format.format(from.getTime()) + "&to=" + format.format(to.getTime());
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(8000); connection.setReadTimeout(8000); connection.setRequestMethod("GET");
        try {
            int status = connection.getResponseCode(); if (status < 200 || status >= 300) throw new IllegalStateException("환율 조회 실패 (HTTP " + status + ")");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) { byte[] buffer = new byte[4096]; int count; while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count); }
            JSONArray rows = new JSONArray(output.toString("UTF-8")); TreeMap<String, Double> rates = new TreeMap<>();
            for (int i = 0; i < rows.length(); i++) { JSONObject row = rows.getJSONObject(i); rates.put(row.getString("date"), row.getDouble("rate")); }
            if (rates.isEmpty()) throw new IllegalStateException("해당 월 환율 데이터가 없습니다.");
            return rates;
        } finally { connection.disconnect(); }
    }

    public static Map.Entry<String, Double> rateOnOrBefore(TreeMap<String, Double> rates, String approvalDate) {
        Map.Entry<String, Double> entry = rates.floorEntry(approvalDate);
        return entry;
    }

    public static boolean applyUsdKrw(LedgerTransaction transaction, TreeMap<String, Double> rates) {
        if (!"USD".equals(transaction.foreignCurrency) || transaction.amount != 0) return transaction.amount != 0;
        String approvalDate = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date(transaction.dateMillis));
        Map.Entry<String, Double> entry = rateOnOrBefore(rates, approvalDate); if (entry == null) return false;
        transaction.fxRate = entry.getValue(); transaction.fxRateDate = entry.getKey();
        long won = Math.round(Math.abs(transaction.foreignAmount) * transaction.fxRate);
        transaction.amount = transaction.foreignAmount < 0 ? -won : won;
        transaction.memo = String.format(Locale.KOREA, "해외승인 USD %,.2f × %,.2f원 (환율일 %s)", Math.abs(transaction.foreignAmount), transaction.fxRate, transaction.fxRateDate);
        return true;
    }
}
