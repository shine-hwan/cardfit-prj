package com.cardfit.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Device-local ledger. The JSON payload is encrypted with an Android Keystore AES/GCM key. */
public final class LedgerStore {
    private static final String PREFS = "cardfit_local_v1";
    private static final String DATA = "encrypted_ledger";
    private static final String KEY_ALIAS = "cardfit_ledger_key_v1";
    private final SharedPreferences prefs;
    private final ArrayList<CardAccount> cards = new ArrayList<>();
    private final ArrayList<LedgerTransaction> transactions = new ArrayList<>();
    private final HashSet<String> alertedThresholds = new HashSet<>();
    /** Unregistered cards ("삼성|1234") the user chose to ignore: their notices are no longer stored. */
    private final HashSet<String> ignoredCards = new HashSet<>();
    private long globalMonthlyLimit;
    private boolean globalAlert80 = true, globalAlert90 = true, globalAlert100 = true;
    private String loadError = "";

    public LedgerStore(Context context) {
        prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String encrypted = prefs.getString(DATA, "");
        if (encrypted.isEmpty()) return;
        try { readJson(decrypt(encrypted)); }
        catch (Exception e) { loadError = "기기 암호화 저장소를 읽을 수 없어요. 앱 데이터를 초기화하지 않고 보존했습니다."; }
    }

    public synchronized List<CardAccount> cards() { return new ArrayList<>(cards); }
    public synchronized List<LedgerTransaction> transactions() { return new ArrayList<>(transactions); }
    public synchronized String loadError() { return loadError; }
    /** Overall limit = sum of the registered cards' monthly limits (no separate value is entered). */
    public synchronized long globalMonthlyLimit() {
        long sum = 0;
        for (CardAccount card : cards) sum += Math.max(0, card.monthlyLimit);
        return sum;
    }
    public synchronized boolean globalAlert80() { return globalAlert80; }
    public synchronized boolean globalAlert90() { return globalAlert90; }
    public synchronized boolean globalAlert100() { return globalAlert100; }
    public synchronized boolean saveGlobalLimit(long limit, boolean a80, boolean a90, boolean a100) {
        globalMonthlyLimit = limit; globalAlert80 = a80; globalAlert90 = a90; globalAlert100 = a100; return persist();
    }
    public synchronized CardAccount card(String id) {
        for (CardAccount c : cards) if (c.id.equals(id)) return c;
        return null;
    }

    public synchronized boolean saveCard(CardAccount card) {
        for (int i = 0; i < cards.size(); i++) if (cards.get(i).id.equals(card.id)) { cards.set(i, card); return persist(); }
        cards.add(card); return persist();
    }

    public synchronized boolean deleteCard(String id) {
        for (int i = cards.size() - 1; i >= 0; i--) if (cards.get(i).id.equals(id)) cards.remove(i);
        for (int i = transactions.size() - 1; i >= 0; i--) if (transactions.get(i).cardId.equals(id)) transactions.remove(i);
        return persist();
    }

    public synchronized boolean addTransaction(LedgerTransaction transaction) {
        if (!transaction.fingerprint.isEmpty()) {
            for (LedgerTransaction t : transactions) if (transaction.fingerprint.equals(t.fingerprint)) return false;
        }
        transactions.add(transaction); return persist();
    }

    public synchronized boolean updateTransaction(LedgerTransaction transaction) {
        for (int i = 0; i < transactions.size(); i++) if (transactions.get(i).id.equals(transaction.id)) {
            transactions.set(i, transaction); return persist();
        }
        return false;
    }

    public synchronized boolean deleteTransaction(String id) {
        for (int i = transactions.size() - 1; i >= 0; i--) if (transactions.get(i).id.equals(id)) transactions.remove(i);
        return persist();
    }

    /** Deletes many transactions with a single encrypted write. @return number removed, or -1 when saving failed. */
    public synchronized int deleteTransactions(java.util.Collection<String> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        HashSet<String> set = new HashSet<>(ids); int removed = 0;
        for (int i = transactions.size() - 1; i >= 0; i--) if (set.contains(transactions.get(i).id)) { transactions.remove(i); removed++; }
        if (removed == 0) return 0;
        return persist() ? removed : -1;
    }

    /**
     * Links stored unregistered approvals to a (newly) registered card: same card company and the same
     * last 4 digits, or no digits in the notice when this is the only registered card of that company.
     * @return number of transactions linked.
     */
    public synchronized int assignUnregistered(CardAccount card) {
        if (card == null || card.issuer == null || card.issuer.trim().isEmpty()) return 0;
        String four = CardMatcher.cardFour(card);
        String canonical = BankNoticeParser.issuer(card.issuer);
        if (canonical.isEmpty()) canonical = card.issuer.trim();
        int sameIssuerCards = 0;
        for (CardAccount c : cards) if (CardMatcher.sameIssuer(c.issuer, canonical)) sameIssuerCards++;
        int linked = 0;
        for (LedgerTransaction t : transactions) {
            if (!t.isUnregisteredCard() || !CardMatcher.sameIssuer(card.issuer, t.detectedIssuer)) continue;
            boolean digits = !four.isEmpty() && (four.equals(t.detectedLastFour) || CardMatcher.compatible(four, t.detectedLastFour));
            boolean noDigits = t.detectedLastFour.isEmpty() && sameIssuerCards <= 1;
            if (digits || noDigits) { t.cardId = card.id; linked++; }
        }
        ignoredCards.remove(canonical + "|" + four);
        if (linked > 0 && !persist()) return 0;
        return linked;
    }

    /** Automatic registrations not yet confirmed by the user, newest first. */
    public synchronized List<LedgerTransaction> unreviewed() {
        ArrayList<LedgerTransaction> out = new ArrayList<>();
        for (LedgerTransaction t : transactions) if (!t.reviewed) out.add(t);
        java.util.Collections.sort(out, (a, b) -> Long.compare(b.dateMillis, a.dateMillis));
        return out;
    }

    /** Marks the given transactions as looked at. */
    public synchronized boolean markReviewed(java.util.Collection<String> ids) {
        HashSet<String> set = new HashSet<>(ids); boolean changed = false;
        for (LedgerTransaction t : transactions) if (!t.reviewed && set.contains(t.id)) { t.reviewed = true; changed = true; }
        return !changed || persist();
    }

    /**
     * The card for an approval of a card company / number that is not registered: an existing card of that company
     * whose 끝 4자리 agrees (or, without digits, the company's only card / its card without digits), otherwise a new
     * card added automatically ("자동 추가", limit not set). Returns null when the company is unknown or saving fails.
     */
    public synchronized CardAccount autoCard(String issuer, String four) {
        CardAccount card = findOrCreateAutoCard(issuer, four);
        if (card != null && card.autoCreated && !cards.contains(card)) { cards.add(card); if (!persist()) { cards.remove(card); return null; } }
        return card;
    }

    private CardAccount findOrCreateAutoCard(String issuer, String four) {
        if (issuer == null || issuer.trim().isEmpty()) return null;
        CardAccount probe = new CardAccount(); probe.lastFour = four == null ? "" : four;
        String f = CardMatcher.cardFour(probe);
        CardAccount withoutDigits = null; int sameCompany = 0; CardAccount only = null;
        for (CardAccount c : cards) {
            if (!CardMatcher.sameIssuer(c.issuer, issuer)) continue;
            sameCompany++; only = c;
            String cf = CardMatcher.cardFour(c);
            if (!f.isEmpty() && !cf.isEmpty() && (cf.equals(f) || CardMatcher.compatible(cf, f))) return c;
            if (cf.isEmpty()) withoutDigits = c;
        }
        if (f.isEmpty()) {
            if (withoutDigits != null) return withoutDigits;
            if (sameCompany == 1) return only;
        }
        CardAccount card = new CardAccount();
        card.issuer = issuer;
        card.name = issuer + (issuer.endsWith("뱅크") ? " 카드" : "카드") + (f.isEmpty() ? "" : " " + f);
        card.lastFour = f;
        card.autoCreated = true;
        return card;
    }

    /** Links every stored unregistered approval with a known card company to a card, adding cards as needed. */
    public synchronized int adoptUnregistered() {
        int linked = 0; boolean added = false;
        for (LedgerTransaction t : transactions) {
            if (!t.cardId.isEmpty() || t.detectedIssuer.isEmpty() || ignoredCards.contains(t.unregisteredKey())) continue;
            CardAccount card = findOrCreateAutoCard(t.detectedIssuer, t.detectedLastFour);
            if (card == null) continue;
            if (!cards.contains(card)) { cards.add(card); added = true; }
            t.cardId = card.id; linked++;
        }
        if ((linked > 0 || added) && !persist()) return 0;
        return linked;
    }

    /** Removes automatically added cards that no longer have any transaction (e.g. all deleted as not payments). */
    public synchronized int pruneEmptyAutoCards() {
        int removed = 0;
        for (int i = cards.size() - 1; i >= 0; i--) {
            CardAccount c = cards.get(i);
            if (!c.autoCreated) continue;
            boolean used = false;
            for (LedgerTransaction t : transactions) if (t.cardId.equals(c.id)) { used = true; break; }
            if (!used) { cards.remove(i); removed++; }
        }
        if (removed > 0) persist();
        return removed;
    }

    public synchronized boolean isIgnoredCard(String key) { return ignoredCards.contains(key); }
    public synchronized int ignoredCardCount() { return ignoredCards.size(); }
    public synchronized boolean ignoreCards(java.util.Collection<String> keys) { ignoredCards.addAll(keys); return persist(); }
    public synchronized boolean unignoreCards(java.util.Collection<String> keys) { ignoredCards.removeAll(keys); return persist(); }
    public synchronized boolean clearIgnoredCards() { ignoredCards.clear(); return persist(); }

    public synchronized boolean hasAlert(String key) { return alertedThresholds.contains(key); }
    public synchronized boolean markAlert(String key) { alertedThresholds.add(key); return persist(); }

    private void readJson(String plain) throws Exception {
        JSONObject root = new JSONObject(plain);
        globalMonthlyLimit = root.optLong("globalLimit", 0); globalAlert80 = root.optBoolean("global80", true);
        globalAlert90 = root.optBoolean("global90", true); globalAlert100 = root.optBoolean("global100", true);
        JSONArray ca = root.optJSONArray("cards");
        if (ca != null) for (int i = 0; i < ca.length(); i++) cards.add(CardAccount.fromJson(ca.getJSONObject(i)));
        JSONArray ta = root.optJSONArray("transactions");
        if (ta != null) for (int i = 0; i < ta.length(); i++) transactions.add(LedgerTransaction.fromJson(ta.getJSONObject(i)));
        JSONArray aa = root.optJSONArray("alerts");
        if (aa != null) for (int i = 0; i < aa.length(); i++) alertedThresholds.add(aa.getString(i));
        JSONArray ia = root.optJSONArray("ignoredCards");
        if (ia != null) for (int i = 0; i < ia.length(); i++) ignoredCards.add(ia.getString(i));
    }

    private boolean persist() {
        try {
            JSONObject root = new JSONObject(); JSONArray ca = new JSONArray(); JSONArray ta = new JSONArray(); JSONArray aa = new JSONArray();
            for (CardAccount c : cards) ca.put(c.toJson());
            for (LedgerTransaction t : transactions) ta.put(t.toJson());
            for (String a : alertedThresholds) aa.put(a);
            JSONArray ia = new JSONArray(); for (String k : ignoredCards) ia.put(k); root.put("ignoredCards", ia);
            root.put("cards", ca); root.put("transactions", ta); root.put("alerts", aa);
            root.put("globalLimit", globalMonthlyLimit); root.put("global80", globalAlert80); root.put("global90", globalAlert90); root.put("global100", globalAlert100);
            return prefs.edit().putString(DATA, encrypt(root.toString())).commit();
        } catch (Exception e) { loadError = "저장에 실패했어요. 저장 공간을 확인해 주세요."; return false; }
    }

    private String encrypt(String plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, secretKey());
        byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] iv = cipher.getIV();
        byte[] payload = new byte[iv.length + encrypted.length]; System.arraycopy(iv, 0, payload, 0, iv.length);
        System.arraycopy(encrypted, 0, payload, iv.length, encrypted.length);
        return Base64.encodeToString(payload, Base64.NO_WRAP);
    }

    private String decrypt(String value) throws Exception {
        byte[] payload = Base64.decode(value, Base64.NO_WRAP); byte[] iv = new byte[12];
        System.arraycopy(payload, 0, iv, 0, iv.length); byte[] encrypted = new byte[payload.length - iv.length];
        System.arraycopy(payload, iv.length, encrypted, 0, encrypted.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.DECRYPT_MODE, secretKey(), new GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
    }

    private SecretKey secretKey() throws Exception {
        KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore"); keyStore.load(null);
        if (keyStore.containsAlias(KEY_ALIAS)) return ((KeyStore.SecretKeyEntry) keyStore.getEntry(KEY_ALIAS, null)).getSecretKey();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }
}
