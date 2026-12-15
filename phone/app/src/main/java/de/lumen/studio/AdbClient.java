package de.lumen.studio;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayDeque;
import java.util.Base64;

/**
 * Minimaler ADB-Client ueber WLAN (TCP), ohne adb.exe. Kann: verbinden und anmelden, "shell:" (Text),
 * "exec:" (Binaerdaten), Dateien per "sync:" hochladen. Es gibt immer nur einen Dienst gleichzeitig.
 * Enthaelt bewusst keine Android-Klassen, damit er am PC geprueft werden kann.
 */
public class AdbClient implements java.io.Closeable {
    static final int SYNC = 0x434e5953, CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f,
            OKAY = 0x59414b4f, CLSE = 0x45534c43, WRTE = 0x45545257;
    static final int VERSION = 0x01000001;
    static final int MAX_DATA = 256 * 1024;
    static final byte[] SHA1_PREFIX = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    public static class AdbException extends IOException {
        public AdbException(String message) { super(message); }
    }

    /** Der Schluessel dieses Geraets; der Stick merkt sich ihn nach "Immer zulassen". */
    public static class Key {
        final RSAPrivateCrtKey key;
        public Key(byte[] pkcs8) throws Exception {
            key = (RSAPrivateCrtKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        }

        public static byte[] generate() throws Exception {
            java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair().getPrivate().getEncoded();
        }

        byte[] sign(byte[] token) throws Exception {
            byte[] input = new byte[SHA1_PREFIX.length + token.length];
            System.arraycopy(SHA1_PREFIX, 0, input, 0, SHA1_PREFIX.length);
            System.arraycopy(token, 0, input, SHA1_PREFIX.length, token.length);
            // Das Token ist schon der Hash: nicht noch einmal hashen (also NONEwithRSA).
            Signature signature = Signature.getInstance("NONEwithRSA");
            signature.initSign((PrivateKey) key);
            signature.update(input);
            return signature.sign();
        }

        /** Oeffentlicher Schluessel im Android-Format, Base64 plus Name und 0-Byte. */
        public byte[] publicKey(String name) {
            BigInteger n = key.getModulus();
            BigInteger r32 = BigInteger.ONE.shiftLeft(32);
            int n0inv = r32.subtract(n.remainder(r32).modInverse(r32)).intValue();
            BigInteger rr = BigInteger.ONE.shiftLeft(2048 * 2).mod(n);
            ByteBuffer buffer = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
            buffer.putInt(64);
            buffer.putInt(n0inv);
            buffer.put(littleEndian(n, 256));
            buffer.put(littleEndian(rr, 256));
            buffer.putInt(key.getPublicExponent().intValue());
            String text = Base64.getEncoder().encodeToString(buffer.array()) + " " + name;
            byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
            byte[] result = new byte[bytes.length + 1];
            System.arraycopy(bytes, 0, result, 0, bytes.length);
            return result;
        }

        static byte[] littleEndian(BigInteger value, int length) {
            byte[] big = value.toByteArray();
            byte[] out = new byte[length];
            for (int i = 0; i < length; i++) {
                int from = big.length - 1 - i;
                out[i] = from >= 0 ? big[from] : 0;
            }
            return out;
        }
    }

    private final Socket socket = new Socket();
    private InputStream in;
    private OutputStream out;
    private int peerMax = 4096;
    private int nextId = 1;
    private int remoteId, localId;
    private boolean acked, closed;
    private final ArrayDeque<byte[]> inbox = new ArrayDeque<byte[]>();
    public String banner = "";

    /** Verbindet und meldet sich an. Beim ersten Mal muss am Fernseher "Zulassen" bestaetigt werden. */
    public static AdbClient connect(String host, Key key, String keyName) throws Exception {
        AdbClient client = new AdbClient();
        try {
            client.open(host, key, keyName);
        } catch (Exception e) {
            client.close();
            throw e;
        }
        return client;
    }

    private void open(String host, Key key, String keyName) throws Exception {
        try {
            socket.connect(new InetSocketAddress(host, 5555), 6000);
        } catch (IOException e) {
            throw new AdbException("Keine Verbindung zu " + host + ". Ist der Stick an, im selben WLAN und ADB-Debugging eingeschaltet?");
        }
        socket.setTcpNoDelay(true);
        socket.setSoTimeout(90000); // Zeit zum Bestaetigen am Fernseher
        in = new java.io.BufferedInputStream(socket.getInputStream(), 65536);
        out = new java.io.BufferedOutputStream(socket.getOutputStream(), 65536);
        send(CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.US_ASCII));
        boolean signed = false;
        while (true) {
            int[] head = new int[3];
            byte[] data = readMessage(head);
            int command = head[0];
            if (command == CNXN) {
                peerMax = Math.max(4096, Math.min(head[2] > 0 ? head[2] : 4096, MAX_DATA));
                banner = new String(data, StandardCharsets.UTF_8);
                break;
            }
            if (command == AUTH && head[1] == 1) {
                if (!signed) {
                    signed = true;
                    send(AUTH, 2, 0, key.sign(data));
                } else {
                    send(AUTH, 3, 0, key.publicKey(keyName));
                }
            } else {
                throw new AdbException("Unerwartete Antwort vom Stick (" + Integer.toHexString(command) + ").");
            }
        }
        socket.setSoTimeout(180000);
    }

    // ---- Nachrichten

    private void send(int command, int arg0, int arg1, byte[] data) throws IOException {
        int crc = 0;
        for (byte b : data) crc += b & 0xff;
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command).putInt(arg0).putInt(arg1).putInt(data.length).putInt(crc).putInt(command ^ 0xffffffff);
        out.write(header.array());
        out.write(data);
        out.flush();
    }

    /** Liest eine Nachricht; head wird mit {Befehl, arg0, arg1} gefuellt. */
    private byte[] readMessage(int[] head) throws IOException {
        byte[] raw = new byte[24];
        readFully(raw);
        ByteBuffer buffer = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        head[0] = buffer.getInt();
        head[1] = buffer.getInt();
        head[2] = buffer.getInt();
        int length = buffer.getInt();
        buffer.getInt();
        int magic = buffer.getInt();
        if (magic != (head[0] ^ 0xffffffff) || length < 0 || length > MAX_DATA * 4)
            throw new AdbException("Ungueltige Antwort vom Stick.");
        byte[] data = new byte[length];
        readFully(data);
        return data;
    }

    private void readFully(byte[] target) throws IOException {
        int done = 0;
        while (done < target.length) {
            int count;
            try {
                count = in.read(target, done, target.length - done);
            } catch (java.net.SocketTimeoutException e) {
                throw new AdbException("Der Stick antwortet nicht.");
            }
            if (count < 0) throw new AdbException("Der Stick hat die Verbindung beendet. Wurde die Abfrage am Fernseher abgelehnt?");
            done += count;
        }
    }

    /** Verarbeitet genau eine Nachricht des offenen Dienstes. */
    private void pump() throws IOException {
        int[] head = new int[3];
        byte[] data = readMessage(head);
        // Nachrichten fuer fruehere Dienste (andere Zielnummer) gehoeren nicht zu diesem Dienst.
        if (head[2] != localId && (head[0] == OKAY || head[0] == WRTE || head[0] == CLSE)) return;
        if (head[0] == OKAY) {
            if (remoteId == 0) remoteId = head[1];
            acked = true;
        } else if (head[0] == WRTE) {
            if (remoteId == 0) remoteId = head[1];
            inbox.add(data);
            send(OKAY, localId, remoteId, new byte[0]);
        } else if (head[0] == CLSE) {
            if (remoteId == 0) remoteId = head[1];
            closed = true;
        }
        // Alles andere (z. B. ein spaetes AUTH) wird ignoriert.
    }

    private void openService(String service) throws IOException {
        localId = nextId++;
        remoteId = 0;
        acked = false;
        closed = false;
        inbox.clear();
        send(OPEN, localId, 0, (service + "\0").getBytes(StandardCharsets.UTF_8));
        while (!acked && !closed) pump();
        if (closed && !acked) throw new AdbException("Der Stick hat den Dienst abgelehnt: " + service.split(":")[0]);
    }

    private void write(byte[] data) throws IOException {
        for (int from = 0; from < data.length; from += peerMax) {
            int count = Math.min(peerMax, data.length - from);
            byte[] part = new byte[count];
            System.arraycopy(data, from, part, 0, count);
            acked = false;
            send(WRTE, localId, remoteId, part);
            while (!acked && !closed) pump();
            if (closed) throw new AdbException("Der Stick hat die Verbindung zum Dienst beendet.");
        }
    }

    private byte[] readAll() throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        readAll(result);
        return result.toByteArray();
    }

    private void readAll(OutputStream sink) throws IOException {
        while (true) {
            while (!inbox.isEmpty()) sink.write(inbox.poll());
            if (closed) break;
            pump();
        }
        while (!inbox.isEmpty()) sink.write(inbox.poll());
    }

    private void finishService() throws IOException {
        // Auch wenn der Stick zuerst geschlossen hat: mit CLSE antworten, damit er die Verbindung freigibt.
        if (remoteId != 0) {
            try { send(CLSE, localId, remoteId, new byte[0]); } catch (IOException ignored) { }
        }
    }

    // ---- Dienste

    /** Befehl auf dem Stick ausfuehren, Text zurueck (wie "adb shell"). */
    public String shell(String command) throws IOException {
        openService("shell:" + command);
        byte[] raw = readAll();
        finishService();
        return new String(raw, StandardCharsets.UTF_8).replace("\r\n", "\n").trim();
    }

    /** Wie shell, aber Rohdaten ohne Umwandlung (wie "adb exec-out"). */
    public byte[] exec(String command) throws IOException {
        openService("exec:" + command);
        byte[] raw = readAll();
        finishService();
        return raw;
    }

    /** Wie exec, schreibt aber laufend in sink (fuer grosse Dateien). */
    public void exec(String command, OutputStream sink) throws IOException {
        openService("exec:" + command);
        readAll(sink);
        finishService();
    }

    /** Datei auf den Stick kopieren. */
    public void push(InputStream source, String remotePath, long length) throws IOException {
        openService("sync:");
        byte[] path = (remotePath + ",33206").getBytes(StandardCharsets.UTF_8);
        write(le("SEND", path.length));
        write(path);
        byte[] buffer = new byte[64 * 1024];
        int count;
        while ((count = source.read(buffer)) > 0) {
            write(le("DATA", count));
            byte[] chunk = new byte[count];
            System.arraycopy(buffer, 0, chunk, 0, count);
            write(chunk);
        }
        write(le("DONE", (int) (System.currentTimeMillis() / 1000)));
        while (inbox.isEmpty() && !closed) pump();
        byte[] answer = readAll0();
        if (answer.length >= 4 && new String(answer, 0, 4, StandardCharsets.US_ASCII).equals("OKAY")) {
            write(le("QUIT", 0));
            finishService();
            return;
        }
        String reason = answer.length > 8 ? new String(answer, 8, answer.length - 8, StandardCharsets.UTF_8) : "unbekannt";
        finishService();
        throw new AdbException("Kopieren auf den Stick fehlgeschlagen: " + reason);
    }

    private byte[] readAll0() throws IOException {
        ByteArrayOutputStream result = new ByteArrayOutputStream();
        while (!inbox.isEmpty()) result.write(inbox.poll());
        return result.toByteArray();
    }

    public void push(File file, String remotePath) throws IOException {
        try (InputStream stream = new FileInputStream(file)) { push(stream, remotePath, file.length()); }
    }

    public void push(byte[] bytes, String remotePath) throws IOException {
        push(new java.io.ByteArrayInputStream(bytes), remotePath, bytes.length);
    }

    static byte[] le(String tag, int value) {
        ByteBuffer buffer = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        buffer.put(tag.getBytes(StandardCharsets.US_ASCII)).putInt(value);
        return buffer.array();
    }

    @Override
    public void close() {
        try { socket.close(); } catch (IOException ignored) { }
    }
}
