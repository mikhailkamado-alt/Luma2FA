package app.luma.twofa;

import com.google.zxing.*;
import com.google.zxing.client.result.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.net.URI;
import java.util.Collections;
import java.util.EnumMap;
import java.util.regex.Pattern;
import java.util.Locale;
import java.util.Map;

/** Pure Java. Both the gallery and the camera use the same decoder. */
final class Codes {
    static final int TEXT = 0, LINK = 1, WIFI = 2, PHONE = 3, MAIL = 4, GEO = 5, SMS = 6;
    static final String[] NAMES = {
        "Текст", "Ссылка", "Сеть Wi-Fi", "Телефон", "Почта", "Координаты", "Сообщение"
    };

    private static final Pattern SPACES = Pattern.compile("[\\s\\p{Cntrl}]+");
    private static final Pattern INVISIBLE = Pattern.compile("[\\p{Cc}\\p{Cf}]");
    private static final Pattern COORDS = Pattern.compile("geo:[+-]?\\d+(\\.\\d+)?,[+-]?\\d+(\\.\\d+)?([,;?].*)?");
    private static final Pattern NUMBER = Pattern.compile("(tel|sms|smsto):\\+?[0-9 ()-]{3,30}(:.*)?");
    private static final Pattern EMAIL = Pattern.compile("(mailto:)?[^\\s?@:]+@[^\\s?@]+\\.[^\\s?@]+(\\?[^\\s]*)?");
    private static final Pattern FORMATTING = Pattern.compile("[ ()-]");

    static final class Data {
        final String raw;
        int kind = TEXT;
        String display, target, password, ssid;
        private String brief;

        Data(String s) {
            raw = s;
            display = s;
        }

        String title() {
            return NAMES[kind];
        }

        String summary() {
            if (brief == null) {
                String line = SPACES.matcher(ssid == null ? display : ssid).replaceAll(" ").trim();
                brief = line.length() > 160 ? line.substring(0, 159) + "…" : line;
            }
            return brief;
        }
    }

    private static String normalized(String raw) {
        String s = raw.trim();
        int i = 0;
        while (i < s.length() && s.charAt(i) == '\ufeff') i++;
        return i == 0 ? s : s.substring(i).trim();
    }

    static boolean privateCode(String raw) {
        String s = normalized(raw);
        return s.regionMatches(true, 0, "WIFI:", 0, 5)
                || s.regionMatches(true, 0, "DPP:", 0, 4)
                || s.regionMatches(true, 0, "OTPAUTH:", 0, 8)
                || s.regionMatches(true, 0, "OTPAUTH-MIGRATION:", 0, 18);
    }

    static Data parse(String raw) {
        Data d = new Data(raw);
        String s = normalized(raw);
        String low = s.toLowerCase(Locale.ROOT);
        if (low.startsWith("wifi:")) {
            try {
                Result result =
                        new Result("WIFI:" + s.substring(5), null, null, BarcodeFormat.QR_CODE);
                WifiParsedResult w = new WifiResultParser().parse(result);
                if (w != null) {
                    d.kind = WIFI;
                    d.ssid = w.getSsid();
                    d.password = w.getPassword();
                    String mode = w.getNetworkEncryption();
                    d.display =
                            w.getSsid()
                                    + "\n"
                                    + ("nopass".equalsIgnoreCase(mode) ? "Открытая сеть" : mode);
                }
            } catch (RuntimeException ignored) {
            }
            return d;
        }
        if (INVISIBLE.matcher(s).find()) return d;
        if (low.startsWith("www.") || low.startsWith("http://")
                || low.startsWith("https://") || low.startsWith("geo:")) {
            try {
                String url = low.startsWith("www.") ? "https://" + s : s;
                URI u = new URI(url);
                String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                if ((scheme.equals("https") || scheme.equals("http"))
                        && u.getRawAuthority() != null
                        && !u.getRawAuthority().contains("@")
                        && !u.getRawAuthority().contains("%")
                        && !u.getRawAuthority().startsWith(":")) {
                    d.kind = LINK;
                    d.target = scheme + url.substring(url.indexOf(':'));
                    d.display = s;
                } else if (scheme.equals("geo")
                        && COORDS.matcher(low).matches()) {
                    d.kind = GEO;
                    d.target = "geo:" + s.substring(4);
                }
            } catch (Exception ignored) {
            }
        }
        if (d.kind != TEXT) return d;
        if (NUMBER.matcher(low).matches()) {
            String address = s.substring(s.indexOf(':') + 1);
            d.kind = low.startsWith("tel:") ? PHONE : SMS;
            if (d.kind == PHONE && address.contains(":")) {
                d.kind = TEXT;
                return d;
            }
            d.display = address;
            d.target =
                    (d.kind == PHONE ? "tel:" : "smsto:")
                            + FORMATTING.matcher(address.split(":", 2)[0]).replaceAll("");
        } else if (EMAIL.matcher(low).matches()) {
            d.kind = MAIL;
            d.display = low.startsWith("mailto:") ? s.substring(7) : s;
            d.target = "mailto:" + d.display;
        }
        return d;
    }

    static String escapeWifi(String value) {
        return value.replace("\\", "\\\\")
                .replace(";", "\\;")
                .replace(",", "\\,")
                .replace(":", "\\:")
                .replace("\"", "\\\"");
    }

    static String wifi(String name, String secret) {
        return "WIFI:T:"
                + (secret.isEmpty() ? "nopass" : "WPA")
                + ";S:"
                + escapeWifi(name)
                + ";"
                + (secret.isEmpty() ? "" : "P:" + escapeWifi(secret) + ";")
                + ";";
    }

    static BitMatrix generate(String text, int size) throws WriterException {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 4);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
        return new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints);
    }

    interface Ink {
        void run(int left, int top, int right, int bottom);
    }

    /** Paint contiguous black runs with exact integer edges. The matrix includes quiet zones. */
    static void paint(BitMatrix modules, int size, Ink ink) {
        int n = modules.getWidth();
        if (size < n) throw new IllegalArgumentException("QR output too small");
        int scale = size / n, pad = (size - n * scale) / 2;
        for (int row = 0; row < n; row++) {
            int y = pad + row * scale;
            for (int x = 0; x < n;) {
                if (!modules.get(x, row)) { x++; continue; }
                int left = x++;
                while (x < n && modules.get(x, row)) x++;
                ink.run(pad + left * scale, y, pad + x * scale, y + scale);
            }
        }
    }

    static final class Reader {
        private static final Map<DecodeHintType, Object> HARD =
                Collections.singletonMap(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        private final QRCodeReader qr = new QRCodeReader();

        private String attempt(LuminanceSource source, boolean thorough, boolean global) {
            try {
                BinaryBitmap b = new BinaryBitmap(global
                        ? new GlobalHistogramBinarizer(source) : new HybridBinarizer(source));
                return qr.decode(b, thorough ? HARD : null).getText();
            } catch (ReaderException | RuntimeException ignored) {
                return null;
            } finally {
                qr.reset();
            }
        }

        // Camera scratch belongs exclusively to this attempt. Invert it in place.
        String camera(byte[] pixels, int side, int phase) {
            LuminanceSource src = plane(pixels, side, side);
            String value = attempt(src, phase % 3 == 0, false);
            if (value == null && (phase & 1) == 0) {
                invert(pixels, side * side);
                value = attempt(src, true, false);
            }
            return value;
        }

        String photo(byte[] pixels, int w, int h) {
            LuminanceSource src = plane(pixels, w, h);
            String value = attempt(src, true, false);
            if (value != null || Thread.currentThread().isInterrupted()) return value;
            invert(pixels, w * h);
            value = attempt(src, true, false);
            if (value != null || Thread.currentThread().isInterrupted()) return value;
            invert(pixels, w * h);
            value = attempt(src, true, true);
            int min = Math.min(w, h);
            if (value == null && min > 200) {
                for (int i = 0; i < 2; i++) {
                    if (Thread.currentThread().isInterrupted()) return null;
                    int side = (int) (min * (i == 0 ? .82f : .5f));
                    value = attempt(src.crop((w - side) / 2, (h - side) / 2, side, side), true, false);
                    if (value != null) break;
                }
            }
            return value;
        }

        private static LuminanceSource plane(byte[] data, int w, int h) {
            return new PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false);
        }

        private static void invert(byte[] data, int count) {
            for (int i = 0; i < count; i++) data[i] = (byte) ~data[i];
        }
    }

    // Same channel weighting as ZXing RGBLuminanceSource, converted a strip at a time.
    static void luminance(int[] rgb, int count, byte[] y, int offset) {
        for (int i = 0; i < count; i++) {
            int c = rgb[i];
            y[offset + i] = (byte) (((c >> 16 & 255) + (c >> 7 & 510) + (c & 255)) >> 2);
        }
    }
}
