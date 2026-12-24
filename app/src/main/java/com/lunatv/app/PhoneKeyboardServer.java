package com.lunatv.app;

import android.graphics.Bitmap;
import android.graphics.Color;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.Locale;

/**
 * Lightweight, short-lived local-LAN HTTP server that lets users scan a QR
 * code on their TV and type/paste credentials or 2FA codes from their phone
 * directly into the focused input field inside Luna TV's WebView.
 */
class PhoneKeyboardServer {

    interface Callback {
        void onText(String text, boolean submit);
        void onAction(String action);
    }

    private static final String TOKEN_CHARS = "abcdefghjkmnpqrstuvwxyz23456789";

    private final Callback callback;
    private final String token;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;
    private int port;

    PhoneKeyboardServer(Callback callback) {
        this.callback = callback;
        this.token = generateToken(6);
    }

    String start() throws IOException {
        String ip = findLanIpv4();
        if (ip == null) {
            throw new IOException("No local Wi-Fi/Ethernet IP address found.");
        }
        serverSocket = new ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"));
        port = serverSocket.getLocalPort();
        running = true;

        acceptThread = new Thread(this::acceptLoop, "luna-phone-kbd");
        acceptThread.setDaemon(true);
        acceptThread.start();

        return "http://" + ip + ":" + port + "/" + token;
    }

    void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
    }

    private void acceptLoop() {
        while (running) {
            Socket socket = null;
            try {
                socket = serverSocket.accept();
                socket.setSoTimeout(5000);
                final Socket client = socket;
                Thread worker = new Thread(() -> handleClient(client), "luna-phone-kbd-req");
                worker.setDaemon(true);
                worker.start();
            } catch (IOException e) {
                if (socket != null) {
                    try {
                        socket.close();
                    } catch (IOException ignored) {
                    }
                }
                if (!running) break;
            }
        }
    }

    private void handleClient(Socket socket) {
        try (Socket s = socket;
             InputStream in = new BufferedInputStream(s.getInputStream());
             OutputStream out = s.getOutputStream()) {

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) return;

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.US);
            String path = parts[1];
            int qIdx = path.indexOf('?');
            if (qIdx >= 0) path = path.substring(0, qIdx);

            int contentLength = 0;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                if (line.toLowerCase(Locale.US).startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(line.substring(15).trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }

            String expectedBase = "/" + token;
            String expectedPost = "/" + token + "/send";

            if ("GET".equals(method) && expectedBase.equals(path)) {
                sendResponse(out, "200 OK", "text/html; charset=utf-8",
                        buildMobilePageHtml(expectedPost));
            } else if ("POST".equals(method) && expectedPost.equals(path)) {
                if (contentLength > 16384) {
                    sendResponse(out, "413 Payload Too Large", "text/plain", "Too large");
                    return;
                }
                String body = readBody(in, contentLength);
                try {
                    JSONObject obj = new JSONObject(body);
                    String action = obj.optString("action", "text");
                    if ("text".equals(action)) {
                        String text = obj.optString("text", "");
                        boolean submit = obj.optBoolean("submit", false);
                        callback.onText(text, submit);
                    } else {
                        callback.onAction(action);
                    }
                    sendResponse(out, "200 OK", "application/json", "{\"ok\":true}");
                } catch (JSONException e) {
                    sendResponse(out, "400 Bad Request", "application/json", "{\"ok\":false}");
                }
            } else {
                sendResponse(out, "404 Not Found", "text/plain", "Not found");
            }
        } catch (IOException ignored) {
        }
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) break;
        }
        if (b == -1 && buf.size() == 0) return null;
        return new String(buf.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String readBody(InputStream in, int length) throws IOException {
        if (length <= 0) return "";
        byte[] data = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(data, read, length - read);
            if (n < 0) break;
            read += n;
        }
        return new String(data, 0, read, StandardCharsets.UTF_8);
    }

    private static void sendResponse(OutputStream out, String status, String contentType,
                                     String body) throws IOException {
        byte[] bodyBytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + bodyBytes.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bodyBytes);
        out.flush();
    }

    private static String buildMobilePageHtml(String postPath) {
        return "<!doctype html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>Luna TV Remote Input</title>"
                + "<style>"
                + "body{margin:0;padding:24px;font-family:-apple-system,system-ui,sans-serif;"
                + "background:#0d0d1a;color:#fff;max-width:480px;margin-inline:auto}"
                + "h1{font-size:22px;margin:0 0 6px}p{color:#b0b0c8;font-size:14px;margin:0 0 20px}"
                + "input{width:100%;box-sizing:border-box;padding:14px;border-radius:10px;"
                + "border:1px solid #3a3a5c;background:#1a1a2e;color:#fff;font-size:16px}"
                + "button{width:100%;padding:14px;margin-top:10px;border:0;border-radius:10px;"
                + "font-size:16px;font-weight:600;color:#fff;background:#6c3fc5;cursor:pointer}"
                + ".sec{background:#262640}.row{display:flex;gap:10px}.row button{flex:1}"
                + "#status{margin-top:14px;font-size:14px;color:#8be9a8;min-height:20px;text-align:center}"
                + "</style></head><body>"
                + "<h1>Luna TV Phone Keyboard</h1>"
                + "<p>Focus the input box on your TV, then type or paste below.</p>"
                + "<input id='txt' type='text' autocomplete='off' autocapitalize='off' "
                + "spellcheck='false' placeholder='Email, password, or 2FA code'>"
                + "<button onclick='send(false)'>Send to TV</button>"
                + "<button class='sec' onclick='send(true)'>Send + Submit (Enter)</button>"
                + "<div class='row'>"
                + "<button class='sec' onclick='act(\"clear\")'>Clear Field</button>"
                + "<button class='sec' onclick='act(\"next\")'>Next Field</button>"
                + "</div>"
                + "<div class='row'>"
                + "<button class='sec' onclick='toggleMask()' id='maskBtn'>Hide Text</button>"
                + "<button class='sec' onclick='act(\"backspace\")'>Backspace</button>"
                + "</div>"
                + "<div id='status'></div>"
                + "<script>"
                + "var postUrl=" + JSONObject.quote(postPath) + ";"
                + "function st(m,e){var el=document.getElementById('status');el.style.color=e?'#ff7b7b':'#8be9a8';el.textContent=m;}"
                + "function post(obj){return fetch(postUrl,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(obj)}).then(r=>r.ok?st('Sent!'):st('Failed',true)).catch(()=>st('Connection lost',true));}"
                + "function send(sub){var el=document.getElementById('txt');post({action:'text',text:el.value,submit:sub});el.value='';el.focus();}"
                + "function act(a){post({action:a});}"
                + "function toggleMask(){var el=document.getElementById('txt');var b=document.getElementById('maskBtn');if(el.type==='text'){el.type='password';b.textContent='Show Text';}else{el.type='text';b.textContent='Hide Text';}}"
                + "document.getElementById('txt').addEventListener('keydown',function(e){if(e.key==='Enter'){send(true);}});"
                + "</script></body></html>";
    }

    private static String generateToken(int len) {
        SecureRandom rng = new SecureRandom();
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(TOKEN_CHARS.charAt(rng.nextInt(TOKEN_CHARS.length())));
        }
        return sb.toString();
    }

    private static String findLanIpv4() {
        try {
            String fallback = null;
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null) continue;
                    if (ip.startsWith("192.168.") || ip.startsWith("10.")) {
                        return ip;
                    }
                    if (fallback == null) {
                        fallback = ip;
                    }
                }
            }
            return fallback;
        } catch (Exception ignored) {
            return null;
        }
    }

    static Bitmap generateQrBitmap(String content, int sizePx) throws WriterException {
        BitMatrix matrix = new QRCodeWriter().encode(
                content, BarcodeFormat.QR_CODE, sizePx, sizePx);
        int width = matrix.getWidth();
        int height = matrix.getHeight();
        int[] pixels = new int[width * height];
        for (int y = 0; y < height; y++) {
            int offset = y * width;
            for (int x = 0; x < width; x++) {
                pixels[offset + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
            }
        }
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height);
        return bitmap;
    }
}
