package com.cardfit.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Reads card usage rows from an Excel (.xlsx) or CSV file with the columns 카드사, 사용일자, 가맹점, 금액, 할부여부
 * (in that order, or in any order when the first row holds those headers). 할부여부 is optional: a number there
 * (3, "3개월", "할부3") is the installment month count; empty, 0, 1 or "일시불" means a one-time payment. No external libraries: an .xlsx
 * file is a zip of XML parts. The old binary .xls format is not supported (save it as .xlsx or .csv).
 */
public final class ExcelImporter {
    public static final class Row {
        public String issuer = "", rawIssuer = "", merchant = "", dateText = "", amountText = "";
        public long dateMillis; public long amount; public boolean dateOnly = true;
        /** 1 = 일시불; otherwise the installment month count from the 할부여부 column. */
        public int installmentMonths = 1;
        public int line;
        public String error = "";
        public boolean ok() { return error.isEmpty(); }
    }

    public static final class Result {
        public final List<Row> rows = new ArrayList<>();
        public String error = "";
        public int skipped;
    }

    private ExcelImporter() {}

    public static Result read(InputStream in, String fileName) {
        Result result = new Result();
        try {
            byte[] data = readAll(in);
            List<List<String>> table;
            boolean zip = data.length > 4 && data[0] == 'P' && data[1] == 'K';
            boolean ole = data.length > 8 && (data[0] & 0xFF) == 0xD0 && (data[1] & 0xFF) == 0xCF;
            if (zip) table = readXlsx(data);
            else if (ole) { result.error = "예전 엑셀(.xls) 형식은 읽을 수 없어요. 엑셀에서 '다른 이름으로 저장 → Excel 통합 문서(.xlsx)' 또는 CSV로 저장해 주세요."; return result; }
            else table = readCsv(data);
            toRows(table, result);
            if (result.rows.isEmpty() && result.error.isEmpty()) result.error = "카드사, 사용일자, 가맹점, 금액 행을 찾지 못했어요.";
        } catch (Exception e) {
            result.error = "파일을 읽지 못했어요: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        return result;
    }

    // ------------------------------------------------------------------ table → rows

    private static final String[][] HEADERS = {
            {"카드사", "카드", "카드명", "카드회사", "issuer", "card"},
            {"사용일자", "사용일", "이용일자", "이용일", "승인일자", "승인일시", "거래일자", "거래일", "일자", "날짜", "date"},
            {"가맹점", "가맹점명", "이용가맹점", "사용처", "상호", "merchant", "store"},
            {"금액", "사용금액", "이용금액", "승인금액", "결제금액", "amount"},
            {"할부여부", "할부", "할부개월", "할부개월수", "할부기간", "할부(개월)", "결제방법", "installment", "installments"}};

    private static void toRows(List<List<String>> table, Result result) {
        int[] col = {0, 1, 2, 3, 4};
        int start = 0;
        for (int r = 0; r < Math.min(10, table.size()); r++) {
            int[] found = {-1, -1, -1, -1, -1}; int hits = 0;
            List<String> row = table.get(r);
            for (int c = 0; c < row.size(); c++) {
                String v = row.get(c).replaceAll("\\s+", "").toLowerCase(Locale.KOREA);
                for (int h = 0; h < HEADERS.length; h++) {
                    if (found[h] >= 0) continue;
                    for (String name : HEADERS[h]) if (v.equals(name)) { found[h] = c; hits++; break; }
                }
            }
            if (hits >= 3) {
                for (int h = 0; h < HEADERS.length; h++) if (found[h] >= 0) col[h] = found[h];
                if (found[4] < 0) col[4] = -1; // Header row without a 할부 column: no installment data.
                start = r + 1; break;
            }
        }
        for (int r = start; r < table.size(); r++) {
            List<String> cells = table.get(r);
            String issuerText = cell(cells, col[0]), dateText = cell(cells, col[1]), merchant = cell(cells, col[2]), amountText = cell(cells, col[3]);
            String installmentText = cell(cells, col[4]);
            if (issuerText.isEmpty() && dateText.isEmpty() && merchant.isEmpty() && amountText.isEmpty()) continue;
            if (amountText.replaceAll("[^0-9]", "").isEmpty() && dateText.replaceAll("[^0-9]", "").isEmpty()) { result.skipped++; continue; } // 합계 행, 제목 행 등
            if (issuerText.trim().isEmpty() && parseDate(dateText) == null) { result.skipped++; continue; } // 합계 행
            Row row = new Row(); row.line = r + 1;
            row.rawIssuer = issuerText.trim(); row.merchant = merchant.trim(); row.dateText = dateText.trim(); row.amountText = amountText.trim();
            String canonical = BankNoticeParser.issuer(issuerText);
            row.issuer = canonical.isEmpty() ? issuerText.trim() : canonical;
            long[] date = parseDate(dateText);
            if (date == null) row.error = "사용일자를 읽지 못함";
            else { row.dateMillis = date[0]; row.dateOnly = date[1] == 1; }
            Long amount = parseAmount(amountText);
            if (amount == null || amount == 0) row.error = row.error.isEmpty() ? "금액을 읽지 못함" : row.error + " · 금액을 읽지 못함";
            else row.amount = amount;
            row.installmentMonths = row.amount < 0 ? 1 : parseInstallment(installmentText);
            if (row.merchant.isEmpty()) row.merchant = row.issuer.isEmpty() ? "카드 사용" : row.issuer + " 사용";
            result.rows.add(row);
        }
    }

    private static String cell(List<String> row, int c) { return c >= 0 && c < row.size() && row.get(c) != null ? row.get(c).trim() : ""; }

    private static final Pattern YMD = Pattern.compile("(\\d{4})\\s*[-./년]\\s*(\\d{1,2})\\s*[-./월]\\s*(\\d{1,2})\\s*일?");
    private static final Pattern YMD_COMPACT = Pattern.compile("(?<!\\d)(\\d{4})(\\d{2})(\\d{2})(?!\\d)");
    private static final Pattern YY_MD = Pattern.compile("(?<!\\d)(\\d{2})\\s*[-./]\\s*(\\d{1,2})\\s*[-./]\\s*(\\d{1,2})(?!\\d)");
    private static final Pattern MD = Pattern.compile("(?<!\\d)(\\d{1,2})\\s*[-./월]\\s*(\\d{1,2})\\s*일?(?!\\d)");
    private static final Pattern HM = Pattern.compile("(?<!\\d)(\\d{1,2}):(\\d{2})(?::(\\d{2}))?");

    /** @return {millis, 1 when no time was given} or null. Accepts Excel date serials (e.g. 46003 or 46003.6). */
    static long[] parseDate(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (t.isEmpty()) return null;
        Calendar c = Calendar.getInstance(); c.clear();
        if (t.matches("\\d{5}(\\.\\d+)?")) {
            double serial = Double.parseDouble(t);
            if (serial < 20000 || serial > 80000) return null;
            long days = (long) Math.floor(serial);
            long seconds = Math.round((serial - days) * 86400);
            c.set(1899, Calendar.DECEMBER, 30, 0, 0, 0);
            c.add(Calendar.DAY_OF_MONTH, (int) days);
            c.add(Calendar.SECOND, (int) seconds);
            return new long[]{c.getTimeInMillis(), seconds == 0 ? 1 : 0};
        }
        int y, mo, d;
        Matcher m;
        if ((m = YMD.matcher(t)).find()) { y = Integer.parseInt(m.group(1)); mo = Integer.parseInt(m.group(2)); d = Integer.parseInt(m.group(3)); }
        else if ((m = YMD_COMPACT.matcher(t)).find()) { y = Integer.parseInt(m.group(1)); mo = Integer.parseInt(m.group(2)); d = Integer.parseInt(m.group(3)); }
        else if ((m = YY_MD.matcher(t)).find()) { y = 2000 + Integer.parseInt(m.group(1)); mo = Integer.parseInt(m.group(2)); d = Integer.parseInt(m.group(3)); }
        else if ((m = MD.matcher(t)).find()) {
            Calendar now = Calendar.getInstance();
            y = now.get(Calendar.YEAR); mo = Integer.parseInt(m.group(1)); d = Integer.parseInt(m.group(2));
            if (mo > now.get(Calendar.MONTH) + 1) y--; // "12/28" read in January is last year
        } else return null;
        if (y < 2000 || y > 2100 || mo < 1 || mo > 12 || d < 1 || d > 31) return null;
        int hh = 0, mi = 0, ss = 0; boolean dateOnly = true;
        Matcher hm = HM.matcher(t.substring(Math.min(t.length(), m.end())));
        if (hm.find()) {
            hh = Integer.parseInt(hm.group(1)); mi = Integer.parseInt(hm.group(2)); ss = hm.group(3) == null ? 0 : Integer.parseInt(hm.group(3));
            if (hh > 23 || mi > 59) { hh = 0; mi = 0; ss = 0; } else dateOnly = false;
        }
        c.set(y, mo - 1, d, hh, mi, ss);
        return new long[]{c.getTimeInMillis(), dateOnly ? 1 : 0};
    }

    /** 할부여부: "3", "3개월", "할부 3", "03" → 3; "", "0", "1", "일시불", "N" → 1 (일시불). Capped at 60. */
    static int parseInstallment(String text) {
        if (text == null) return 1;
        String digits = text.replaceAll("\\.0+$", "").replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 1;
        try { int n = Integer.parseInt(digits.length() > 3 ? digits.substring(0, 3) : digits); return n <= 1 ? 1 : Math.min(60, n); }
        catch (NumberFormatException e) { return 1; }
    }

    /** "12,000", "12,000원", "₩12000", "-3,000", "(3,000)" → won; null when not a number. */
    static Long parseAmount(String text) {
        if (text == null) return null;
        String t = text.trim();
        if (t.isEmpty()) return null;
        boolean negative = t.startsWith("-") || t.startsWith("−") || (t.startsWith("(") && t.endsWith(")")) || t.contains("취소");
        String n = t.replaceAll("[^0-9.]", "");
        if (n.isEmpty() || n.equals(".")) return null;
        try {
            long v = Math.round(Double.parseDouble(n));
            if (v > 100_000_000L) return null;
            return negative ? -v : v;
        } catch (NumberFormatException e) { return null; }
    }

    // ------------------------------------------------------------------ CSV

    private static List<List<String>> readCsv(byte[] data) {
        String text = decode(data);
        List<List<String>> rows = new ArrayList<>();
        char sep = text.indexOf('\t') >= 0 && text.indexOf(',') < 0 ? '\t' : ',';
        List<String> row = new ArrayList<>(); StringBuilder cell = new StringBuilder(); boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') { if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; } else quoted = false; }
                else cell.append(ch);
            } else if (ch == '"') quoted = true;
            else if (ch == sep) { row.add(cell.toString()); cell.setLength(0); }
            else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                row.add(cell.toString()); cell.setLength(0); rows.add(row); row = new ArrayList<>();
            } else cell.append(ch);
        }
        if (cell.length() > 0 || !row.isEmpty()) { row.add(cell.toString()); rows.add(row); }
        return rows;
    }

    /** UTF-8 (with or without BOM), otherwise the Korean Excel default (EUC-KR / MS949). */
    private static String decode(byte[] data) {
        int off = data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB && (data[2] & 0xFF) == 0xBF ? 3 : 0;
        String utf8 = new String(data, off, data.length - off, StandardCharsets.UTF_8);
        if (!utf8.contains("�")) return utf8;
        try { return new String(data, Charset.forName("MS949")); }
        catch (Exception e) { try { return new String(data, Charset.forName("EUC-KR")); } catch (Exception e2) { return utf8; } }
    }

    // ------------------------------------------------------------------ XLSX

    private static List<List<String>> readXlsx(byte[] data) throws Exception {
        byte[] shared = null, sheet = null; String sheetName = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String name = e.getName();
                if (name.equals("xl/sharedStrings.xml")) shared = readAll(zip);
                else if (name.matches("xl/worksheets/sheet\\d+\\.xml")) {
                    // The first sheet (sheet1.xml, or the lowest number present).
                    if (sheetName == null || sheetNumber(name) < sheetNumber(sheetName)) { sheetName = name; sheet = readAll(zip); }
                }
            }
        }
        if (sheet == null) throw new IllegalArgumentException("엑셀 시트를 찾지 못했어요");
        List<String> strings = new ArrayList<>();
        if (shared != null) {
            NodeList sis = parse(shared).getElementsByTagNameNS("*", "si");
            for (int i = 0; i < sis.getLength(); i++) strings.add(textOf((Element) sis.item(i)));
        }
        List<List<String>> rows = new ArrayList<>();
        NodeList rowNodes = parse(sheet).getElementsByTagNameNS("*", "row");
        for (int r = 0; r < rowNodes.getLength(); r++) {
            Element rowEl = (Element) rowNodes.item(r);
            List<String> row = new ArrayList<>();
            NodeList cells = rowEl.getElementsByTagNameNS("*", "c");
            int next = 0;
            for (int i = 0; i < cells.getLength(); i++) {
                Element c = (Element) cells.item(i);
                int index = columnIndex(c.getAttribute("r"));
                if (index < 0) index = next;
                while (row.size() < index) row.add("");
                String type = c.getAttribute("t");
                String value;
                if ("inlineStr".equals(type)) value = textOf(c);
                else {
                    NodeList v = c.getElementsByTagNameNS("*", "v");
                    value = v.getLength() == 0 ? "" : v.item(0).getTextContent();
                    if ("s".equals(type)) {
                        try { int k = Integer.parseInt(value.trim()); value = k >= 0 && k < strings.size() ? strings.get(k) : ""; }
                        catch (NumberFormatException ex) { value = ""; }
                    }
                }
                row.add(value == null ? "" : value);
                next = row.size();
            }
            rows.add(row);
        }
        return rows;
    }

    private static int sheetNumber(String name) {
        try { return Integer.parseInt(name.replaceAll("\\D", "")); } catch (Exception e) { return Integer.MAX_VALUE; }
    }

    /** "C12" → 2. */
    private static int columnIndex(String ref) {
        if (ref == null || ref.isEmpty()) return -1;
        int n = 0, i = 0;
        while (i < ref.length() && Character.isLetter(ref.charAt(i))) { n = n * 26 + (Character.toUpperCase(ref.charAt(i)) - 'A' + 1); i++; }
        return i == 0 ? -1 : n - 1;
    }

    /** Text of all <t> descendants (rich text runs), skipping phonetic <rPh> runs. */
    private static String textOf(Element el) {
        StringBuilder out = new StringBuilder();
        NodeList ts = el.getElementsByTagNameNS("*", "t");
        for (int i = 0; i < ts.getLength(); i++) {
            Node t = ts.item(i);
            Node parent = t.getParentNode();
            if (parent != null && "rPh".equals(parent.getLocalName())) continue;
            out.append(t.getTextContent());
        }
        return out.toString();
    }

    private static Document parse(byte[] xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        try { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); } catch (Exception ignored) {}
        try { f.setExpandEntityReferences(false); } catch (Exception ignored) {}
        return f.newDocumentBuilder().parse(new ByteArrayInputStream(xml));
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n; long total = 0;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n); total += n;
            if (total > 30L * 1024 * 1024) throw new java.io.IOException("파일이 너무 커요 (30MB 초과)");
        }
        return out.toByteArray();
    }
}
