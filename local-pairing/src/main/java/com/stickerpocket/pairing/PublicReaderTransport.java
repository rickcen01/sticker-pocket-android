package com.stickerpocket.pairing;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** One authenticated loopback connection for a fixed, user-requested startup action. */
final class PublicReaderTransport {
    private static final int CNXN = 0x4e584e43, STLS = 0x534c5453, OPEN = 0x4e45504f;
    private static final int OKAY = 0x59414b4f, WRTE = 0x45545257, CLSE = 0x45534c43;
    private static final int TLS_VERSION = 0x01000000;
    private static final int MAX_PAYLOAD = 65536, LOCAL_ID = 1;
    private static final byte[] EMPTY = new byte[0];
    private static final String ACCEPTED = "pocket-public-start";

    private PublicReaderTransport() {}

    static void start(Socket socket, KeyPair identity, String baseApk, String nonce) throws IOException {
        // Wait for the public reader's post-handoff marker before disconnecting.
        String launch = "exec:trap '' HUP; ( CLASSPATH='" + baseApk
                + "' /system/bin/setsid /system/bin/nohup /system/bin/app_process "
                + "/system/bin com.stickerpocket.app.EmbeddedPublicServer " + nonce
                + " </dev/null 2>/dev/null & ) | { IFS= read -r marker && "
                + "[ \"$marker\" = '" + ACCEPTED + "' ] && echo " + ACCEPTED + "; }\0";
        request(socket, identity, launch, ACCEPTED);
    }

    static void startManager(Socket socket, KeyPair identity, java.io.File verifiedStarter) throws IOException {
        String marker = "pocket-manager-start";
        // Android owns this verified installation path. A live manager must not be restarted.
        String launch = "exec:if /system/bin/pidof shizuku_server >/dev/null; then echo " + marker
                + "; elif '" + verifiedStarter.getAbsolutePath() + "' </dev/null >/dev/null 2>&1; then echo "
                + marker + "; fi\0";
        request(socket, identity, launch, marker);
    }

    private static void request(Socket socket, KeyPair identity, String launch, String expected) throws IOException {
        DataInputStream input = new DataInputStream(socket.getInputStream());
        OutputStream output = socket.getOutputStream();
        write(output, CNXN, 0x01000001, MAX_PAYLOAD, ascii("host::\0"));
        Frame upgrade = read(input);
        if (upgrade.command != STLS || upgrade.first != TLS_VERSION || upgrade.second != 0
                || upgrade.data.length != 0) throw invalid();
        write(output, STLS, TLS_VERSION, 0, EMPTY);

        SslUtils.Connection tls = SslUtils.connect(socket, identity);
        Arrays.fill(tls.exported, (byte) 0);
        input = new DataInputStream(tls.input());
        output = tls.output();
        Frame connected = read(input);
        if (connected.command != CNXN || connected.first < TLS_VERSION || connected.second < 4096)
            throw invalid();

        write(output, OPEN, LOCAL_ID, 0, ascii(launch));
        Frame ready = read(input);
        if (ready.command != OKAY || ready.first == 0 || ready.second != LOCAL_ID || ready.data.length != 0)
            throw invalid();
        int remoteId = ready.first;
        ByteArrayOutputStream reply = new ByteArrayOutputStream();
        for (int count = 0; count < 16; count++) {
            Frame frame = read(input);
            if (frame.first != remoteId || frame.second != LOCAL_ID) throw invalid();
            if (frame.command == CLSE && frame.data.length == 0) {
                String marker = new String(reply.toByteArray(), StandardCharsets.US_ASCII);
                if (!marker.equals(expected + "\n") && !marker.equals(expected + "\r\n"))
                    throw invalid();
                write(output, CLSE, LOCAL_ID, remoteId, EMPTY);
                return;
            }
            if (frame.command != WRTE || frame.data.length == 0 || reply.size() + frame.data.length > 64)
                throw invalid();
            reply.write(frame.data, 0, frame.data.length);
            write(output, OKAY, LOCAL_ID, remoteId, EMPTY);
        }
        throw invalid();
    }

    private static byte[] ascii(String value) { return value.getBytes(StandardCharsets.US_ASCII); }

    private static Frame read(DataInputStream in) throws IOException {
        byte[] header = new byte[24];
        in.readFully(header);
        ByteBuffer fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        int command = fields.getInt(), first = fields.getInt(), second = fields.getInt();
        int length = fields.getInt(), sum = fields.getInt(), magic = fields.getInt();
        if (magic != ~command || length < 0 || length > MAX_PAYLOAD) throw invalid();
        byte[] data = new byte[length];
        in.readFully(data);
        if (sum != 0 && sum != checksum(data)) throw invalid();
        return new Frame(command, first, second, data);
    }

    private static void write(OutputStream out, int command, int first, int second, byte[] data)
            throws IOException {
        ByteBuffer header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(command).putInt(first).putInt(second).putInt(data.length)
                .putInt(checksum(data)).putInt(~command);
        out.write(header.array());
        if (data.length > 0) out.write(data);
        out.flush();
    }

    private static int checksum(byte[] data) {
        int sum = 0;
        for (byte value : data) sum += value & 0xff;
        return sum;
    }

    private static IOException invalid() { return new IOException("Unexpected local reader response"); }

    private static final class Frame {
        final int command, first, second;
        final byte[] data;
        Frame(int command, int first, int second, byte[] data) {
            this.command = command;
            this.first = first;
            this.second = second;
            this.data = data;
        }
    }
}
