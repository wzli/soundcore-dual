package li.wenzheng.soundcoredual;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.os.ParcelUuid;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Persistent RFCOMM client for Soundcore devices supporting the 0x0b dual-connection protocol.
 */
public class SoundcoreClient {
    private static final String SOUNDCORE_UUID_PREFIX = "0cf12d31-";
    private static final String ALT_SOUNDCORE_UUID_PREFIX = "011cf5da-";
    private static final UUID[] FALLBACK_UUIDS = new UUID[]{
        UUID.fromString("011cf5da-0000-1000-8000-00805f9b34fb"),
        UUID.fromString("0cf12d31-facb-4e8e-bd80-9ba9118dd66a"),
        UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
    };

    public static class PairedDevice {
        public final int index;
        public final boolean connected;
        public final byte[] macBytes;
        public final String macKey;
        public final String name;

        public PairedDevice(int index, boolean connected, byte[] macBytes, String name) {
            this.index = index;
            this.connected = connected;
            this.macBytes = macBytes;
            this.macKey = toHex(macBytes);
            this.name = name;
        }

        public PairedDevice withConnected(boolean newState) {
            return new PairedDevice(index, newState, macBytes, name);
        }
    }

    public interface Listener {
        void onDevicesUpdated(List<PairedDevice> devices);
        void onDisconnected(String reason);
    }

    private final Object writeLock = new Object();
    private BluetoothSocket socket;
    private BluetoothSocket connectingSocket;
    private OutputStream out;
    private Thread readerThread;
    private volatile boolean closed = false;
    private volatile Listener listener;
    private String connectedMac = null;
    private int connectionGen = 0;

    private final Map<String, PairedDevice> knownDevices = new LinkedHashMap<>();
    private final Map<Integer, PairedDevice> pendingBatch = new LinkedHashMap<>();
    private int pendingBatchTotal = -1;

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public static boolean looksLikeSoundcore(BluetoothDevice d) {
        String name = d.getName();
        if (name != null) {
            String low = name.toLowerCase();
            if (low.contains("soundcore") || low.contains("anker")) {
                return true;
            }
        }
        ParcelUuid[] uuids = d.getUuids();
        if (uuids != null) {
            for (ParcelUuid pu : uuids) {
                if (pu == null || pu.getUuid() == null) continue;
                String u = pu.getUuid().toString().toLowerCase();
                if (u.startsWith(SOUNDCORE_UUID_PREFIX) || u.startsWith(ALT_SOUNDCORE_UUID_PREFIX)) {
                    return true;
                }
            }
        }
        return false;
    }

    public static List<BluetoothDevice> listCandidateDevices(BluetoothAdapter adapter) {
        List<BluetoothDevice> list = new ArrayList<>();
        if (adapter == null) return list;
        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        if (bonded == null) return list;
        list.addAll(bonded);
        Collections.sort(list, new Comparator<BluetoothDevice>() {
            @Override
            public int compare(BluetoothDevice a, BluetoothDevice b) {
                boolean sa = looksLikeSoundcore(a);
                boolean sb = looksLikeSoundcore(b);
                if (sa != sb) return sa ? -1 : 1;
                String na = a.getName() != null ? a.getName() : a.getAddress();
                String nb = b.getName() != null ? b.getName() : b.getAddress();
                return na.compareToIgnoreCase(nb);
            }
        });
        return list;
    }

    public static BluetoothDevice findDevice(BluetoothAdapter adapter, String preferredMac) {
        if (adapter == null) return null;
        List<BluetoothDevice> candidates = listCandidateDevices(adapter);
        if (preferredMac != null && !preferredMac.isEmpty()) {
            for (BluetoothDevice d : candidates) {
                if (preferredMac.equalsIgnoreCase(d.getAddress())) {
                    return d;
                }
            }
        }
        for (BluetoothDevice d : candidates) {
            if (looksLikeSoundcore(d)) {
                return d;
            }
        }
        return candidates.isEmpty() ? null : candidates.get(0);
    }

    private static List<UUID> resolveCandidateUuids(BluetoothDevice dev) {
        List<UUID> primary = new ArrayList<>();
        List<UUID> secondary = new ArrayList<>();
        ParcelUuid[] uuids = dev.getUuids();
        if (uuids != null) {
            for (ParcelUuid pu : uuids) {
                if (pu == null || pu.getUuid() == null) continue;
                UUID u = pu.getUuid();
                String s = u.toString().toLowerCase();
                if (s.startsWith(SOUNDCORE_UUID_PREFIX) || s.startsWith(ALT_SOUNDCORE_UUID_PREFIX)) {
                    if (!primary.contains(u)) primary.add(u);
                } else if (s.startsWith("00001101-")) {
                    if (!secondary.contains(u)) secondary.add(u);
                }
            }
        }
        if (!primary.isEmpty()) {
            return primary;
        }
        List<UUID> all = new ArrayList<>(secondary);
        for (UUID f : FALLBACK_UUIDS) {
            if (!all.contains(f)) all.add(f);
        }
        return all;
    }

    private static void closeQuietly(BluetoothSocket s) {
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private BluetoothSocket[] detachLocked() {
        closed = true;
        connectionGen++;
        connectedMac = null;
        knownDevices.clear();
        pendingBatch.clear();
        pendingBatchTotal = -1;
        BluetoothSocket oldSocket = socket;
        socket = null;
        out = null;
        BluetoothSocket oldConnecting = connectingSocket;
        connectingSocket = null;
        readerThread = null;
        return new BluetoothSocket[]{oldConnecting, oldSocket};
    }

    private synchronized boolean isActiveSocket(BluetoothSocket mySocket) {
        return !closed && socket == mySocket;
    }

    public void connect(BluetoothAdapter adapter, String targetMac) throws IOException {
        ensureConnected(adapter, targetMac);
    }

    private OutputStream ensureConnected(BluetoothAdapter adapter, String targetMac) throws IOException {
        BluetoothSocket[] toClose;
        final int myGen;
        synchronized (this) {
            if (socket != null && socket.isConnected() && connectedMac != null && out != null
                    && (targetMac == null || targetMac.equalsIgnoreCase(connectedMac))) {
                return out;
            }
            toClose = detachLocked();
            closed = false;
            myGen = ++connectionGen;
        }
        closeQuietly(toClose[0]);
        closeQuietly(toClose[1]);

        if (adapter == null || !adapter.isEnabled()) {
            throw new IOException("Bluetooth is turned off");
        }
        BluetoothDevice dev = findDevice(adapter, targetMac);
        if (dev == null) {
            throw new IOException("No paired Soundcore device found");
        }

        List<UUID> uuids = resolveCandidateUuids(dev);
        BluetoothSocket opened = null;
        for (UUID uuid : uuids) {
            for (boolean secure : new boolean[]{true, false}) {
                synchronized (this) {
                    if (closed || myGen != connectionGen) {
                        throw new IOException("Connection cancelled");
                    }
                }
                BluetoothSocket s = null;
                boolean cancelled = false;
                try {
                    s = secure
                        ? dev.createRfcommSocketToServiceRecord(uuid)
                        : dev.createInsecureRfcommSocketToServiceRecord(uuid);
                    synchronized (this) {
                        if (closed || myGen != connectionGen) {
                            cancelled = true;
                        } else {
                            connectingSocket = s;
                        }
                    }
                    if (!cancelled) {
                        s.connect();
                        opened = s;
                        break;
                    }
                } catch (IOException e) {
                    closeQuietly(s);
                } finally {
                    synchronized (this) {
                        if (connectingSocket == s) {
                            connectingSocket = null;
                        }
                    }
                }
                if (cancelled) {
                    closeQuietly(s);
                    throw new IOException("Connection cancelled");
                }
            }
            if (opened != null) {
                break;
            }
        }
        if (opened == null) {
            synchronized (this) {
                if (closed || myGen != connectionGen) {
                    throw new IOException("Connection cancelled");
                }
            }
            String name = dev.getName() != null ? dev.getName() : dev.getAddress();
            throw new IOException("Make sure " + name + " is on and connected");
        }

        final InputStream in;
        final OutputStream os;
        try {
            in = opened.getInputStream();
            os = opened.getOutputStream();
        } catch (IOException e) {
            closeQuietly(opened);
            throw e;
        }

        final BluetoothSocket mySocket = opened;
        boolean cancelled;
        synchronized (this) {
            cancelled = closed || myGen != connectionGen;
            if (!cancelled) {
                socket = mySocket;
                out = os;
                connectedMac = dev.getAddress();
                readerThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        readLoop(mySocket, in);
                    }
                }, "SoundcoreReader");
                readerThread.setDaemon(true);
                readerThread.start();
            }
        }
        if (cancelled) {
            closeQuietly(mySocket);
            throw new IOException("Connection cancelled");
        }
        return os;
    }

    public void close() {
        BluetoothSocket[] toClose;
        synchronized (this) {
            toClose = detachLocked();
        }
        closeQuietly(toClose[0]);
        closeQuietly(toClose[1]);
    }

    private void writeFrame(OutputStream os, byte[] frame) throws IOException {
        synchronized (writeLock) {
            synchronized (this) {
                if (closed || out != os || os == null) {
                    throw new IOException("Connection closed");
                }
            }
            os.write(frame);
            os.flush();
        }
    }

    public void requestDeviceList(BluetoothAdapter adapter, String targetMac) throws IOException {
        OutputStream os = ensureConnected(adapter, targetMac);
        byte[] cmd = withChecksum(new byte[]{0x08, (byte) 0xee, 0x00, 0x00, 0x00, 0x0b, 0x01, 0x0a, 0x00});
        writeFrame(os, cmd);
    }

    public void setDeviceConnected(BluetoothAdapter adapter, String targetMac, byte[] macBytes, boolean connectDevice) throws IOException {
        if (macBytes == null || macBytes.length != 6) {
            throw new IOException("Invalid MAC bytes");
        }
        OutputStream os = ensureConnected(adapter, targetMac);
        byte[] payload = new byte[]{
            0x08, (byte) 0xee, 0x00, 0x00, 0x00,
            0x0b, connectDevice ? (byte) 0x82 : (byte) 0x81,
            0x10, 0x00,
            macBytes[0], macBytes[1], macBytes[2], macBytes[3], macBytes[4], macBytes[5]
        };
        writeFrame(os, withChecksum(payload));
    }

    private void readLoop(BluetoothSocket mySocket, InputStream in) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] tmp = new byte[512];
        String disconnectReason = null;
        try {
            while (isActiveSocket(mySocket)) {
                int n = in.read(tmp);
                if (n < 0) {
                    disconnectReason = "Connection closed";
                    break;
                }
                if (n > 0) {
                    buf.write(tmp, 0, n);
                    byte[] all = buf.toByteArray();
                    int consumed = parseFrames(mySocket, all);
                    if (consumed > 0) {
                        buf.reset();
                        if (consumed < all.length) {
                            buf.write(all, consumed, all.length - consumed);
                        }
                    }
                }
            }
        } catch (IOException e) {
            disconnectReason = e.getMessage() != null ? e.getMessage() : "Connection lost";
        }
        if (disconnectReason != null) {
            Listener l = null;
            boolean shouldClose = false;
            synchronized (this) {
                if (socket == mySocket && !closed) {
                    shouldClose = true;
                    connectedMac = null;
                    knownDevices.clear();
                    pendingBatch.clear();
                    pendingBatchTotal = -1;
                    socket = null;
                    out = null;
                    readerThread = null;
                    l = listener;
                }
            }
            if (shouldClose) {
                closeQuietly(mySocket);
                if (l != null) {
                    l.onDisconnected(disconnectReason);
                }
            }
        }
    }

    private int parseFrames(BluetoothSocket mySocket, byte[] data) {
        int i = 0;
        while (i + 9 <= data.length) {
            if (data[i] != 0x09 || data[i + 1] != (byte) 0xff || data[i + 2] != 0x00 || data[i + 3] != 0x00 || data[i + 4] != 0x01) {
                i++;
                continue;
            }
            int frameLen = (data[i + 7] & 0xff) | ((data[i + 8] & 0xff) << 8);
            if (frameLen < 10 || frameLen > 1024) {
                i++;
                continue;
            }
            if (i + frameLen > data.length) {
                break;
            }
            int sum = 0;
            for (int j = i; j < i + frameLen - 1; j++) {
                sum += (data[j] & 0xff);
            }
            if ((sum & 0xff) != (data[i + frameLen - 1] & 0xff)) {
                i++;
                continue;
            }
            byte cmdGroup = data[i + 5];
            byte cmdId = data[i + 6];

            if (cmdGroup == 0x0b && cmdId == 0x01 && frameLen >= 52) {
                int total = data[i + 9] & 0xff;
                int idx = data[i + 10] & 0xff;
                boolean conn = (data[i + 12] & 0xff) == 1;
                byte[] mac = Arrays.copyOfRange(data, i + 13, i + 19);
                int nameEnd = i + 19;
                int nameLimit = Math.min(i + frameLen - 1, i + 51);
                while (nameEnd < nameLimit && data[nameEnd] != 0) {
                    nameEnd++;
                }
                String name = new String(data, i + 19, nameEnd - (i + 19), StandardCharsets.UTF_8).trim();
                if (name.isEmpty()) {
                    name = formatMac(mac);
                }
                PairedDevice dev = new PairedDevice(idx, conn, mac, name);

                List<PairedDevice> snapshot = null;
                Listener l;
                synchronized (this) {
                    if (socket != mySocket || closed) {
                        return data.length;
                    }
                    if (idx == 1 || total != pendingBatchTotal) {
                        pendingBatch.clear();
                        pendingBatchTotal = total;
                    }
                    pendingBatch.put(idx, dev);
                    if (pendingBatchTotal > 0 && pendingBatch.size() >= pendingBatchTotal) {
                        for (PairedDevice d : pendingBatch.values()) {
                            knownDevices.put(d.macKey, d);
                        }
                        List<String> batchKeys = new ArrayList<>();
                        for (PairedDevice d : pendingBatch.values()) batchKeys.add(d.macKey);
                        knownDevices.keySet().retainAll(batchKeys);
                        snapshot = new ArrayList<>(knownDevices.values());
                        pendingBatch.clear();
                    }
                    l = listener;
                }
                if (snapshot != null && l != null) {
                    l.onDevicesUpdated(snapshot);
                }
            } else if (cmdGroup == 0x0b && cmdId == 0x02 && frameLen >= 17) {
                boolean conn = (data[i + 9] & 0xff) == 1;
                byte[] mac = Arrays.copyOfRange(data, i + 10, i + 16);
                String macKey = toHex(mac);
                if (!macKey.equals("000000000000")) {
                    List<PairedDevice> snapshot = null;
                    Listener l;
                    synchronized (this) {
                        if (socket != mySocket || closed) {
                            return data.length;
                        }
                        PairedDevice existing = knownDevices.get(macKey);
                        if (existing != null) {
                            knownDevices.put(macKey, existing.withConnected(conn));
                            snapshot = new ArrayList<>(knownDevices.values());
                        }
                        l = listener;
                    }
                    if (snapshot != null && l != null) {
                        l.onDevicesUpdated(snapshot);
                    }
                }
            }

            i += frameLen;
        }
        return i;
    }

    private static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(String.format("%02x", x & 0xff));
        }
        return sb.toString();
    }

    private static String formatMac(byte[] mac) {
        return String.format("%02X:%02X:%02X:%02X:%02X:%02X",
            mac[5] & 0xff, mac[4] & 0xff, mac[3] & 0xff, mac[2] & 0xff, mac[1] & 0xff, mac[0] & 0xff);
    }

    private static byte[] withChecksum(byte[] body) {
        byte[] out = new byte[body.length + 1];
        int sum = 0;
        for (int i = 0; i < body.length; i++) {
            out[i] = body[i];
            sum += (body[i] & 0xff);
        }
        out[body.length] = (byte) (sum & 0xff);
        return out;
    }
}
