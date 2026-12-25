package li.wenzheng.soundcoredual;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Floating rounded-card dialog for viewing and toggling Soundcore multipoint connections.
 */
public class MainActivity extends Activity {
    private static final int REQ_BT = 1001;
    private static final String PERM_BT_CONNECT = "android.permission.BLUETOOTH_CONNECT";
    private static final String PREFS_NAME = "soundcore_dual_prefs";
    private static final String PREF_SELECTED_MAC = "selected_headphone_mac";
    private static final String PREF_ORDER_PREFIX = "device_order_";
    private static final long TOGGLE_TIMEOUT_MS = 7000L;

    private static class RowViews {
        LinearLayout row;
        View dot;
        TextView subtitle;
        FrameLayout switchTrack;
        View switchThumb;
    }

    private final SoundcoreClient client = new SoundcoreClient();
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, RowViews> rowCache = new HashMap<>();
    private final List<String> savedOrder = new ArrayList<>();

    private float density;
    private boolean darkMode;
    private int colorSurface;
    private int colorRowBg;
    private int colorRowBorder;
    private int colorTextPrimary;
    private int colorTextMuted;
    private int colorAccent;
    private int colorAccentSoft;
    private int colorPending;

    private TextView titleView;
    private TextView statusView;
    private ProgressBar progressBar;
    private LinearLayout listContainer;
    private Button headphoneBtn;
    private Button orderBtn;
    private Button refreshBtn;

    private String selectedHeadphoneMac = null;
    private String selectedHeadphoneName = "Soundcore";
    private boolean editOrderMode = false;
    private boolean lastRenderedEditMode = false;
    private String pendingMacKey = null;
    private boolean pendingTargetConnect = false;
    private List<SoundcoreClient.PairedDevice> latestDevices = null;
    private AlertDialog pickerDialog = null;

    private final Runnable pendingTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (pendingMacKey != null) {
                pendingMacKey = null;
                progressBar.setVisibility(View.GONE);
                setControlsEnabled(true);
                if (latestDevices != null) {
                    renderDevices(latestDevices);
                }
                statusView.setText("Timed out — tap Refresh if needed");
            }
        }
    };

    private final Runnable backupPollRunnable = new Runnable() {
        @Override
        public void run() {
            if (pendingMacKey != null) {
                requestListAsync(false);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().setDimAmount(0.55f);

        density = getResources().getDisplayMetrics().density;
        darkMode = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;

        if (darkMode) {
            colorSurface = 0xFF1A1D22;
            colorRowBg = 0xFF242931;
            colorRowBorder = 0xFF323944;
            colorTextPrimary = 0xFFF3F4F6;
            colorTextMuted = 0xFF9CA3AF;
            colorAccent = 0xFF2DD4BF;
            colorAccentSoft = 0xFF134E4A;
            colorPending = 0xFFFBBF24;
        } else {
            colorSurface = 0xFFFFFFFF;
            colorRowBg = 0xFFF3F6F8;
            colorRowBorder = 0xFFE2E8F0;
            colorTextPrimary = 0xFF111827;
            colorTextMuted = 0xFF6B7280;
            colorAccent = 0xFF0F766E;
            colorAccentSoft = 0xFFCCFBF1;
            colorPending = 0xFFD97706;
        }

        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setPadding(dp(20), dp(32), dp(20), dp(32));
        backdrop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(20), dp(20), dp(16));
        card.setBackground(makeRoundedBox(colorSurface, 24, 1, colorRowBorder));
        card.setClickable(true);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(makeRoundedBox(colorAccentSoft, 20, 0, 0));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_tile);
        icon.setColorFilter(darkMode ? 0xFFFFFFFF : colorAccent);
        badge.addView(icon, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        badgeLp.setMargins(0, 0, dp(12), 0);
        header.addView(badge, badgeLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleView = new TextView(this);
        titleView.setText("Soundcore");
        titleView.setTextSize(17f);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setTextColor(colorTextPrimary);
        titleCol.addView(titleView);

        LinearLayout subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setGravity(Gravity.CENTER_VERTICAL);

        progressBar = new ProgressBar(this);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(dp(16), dp(16));
        pbLp.setMargins(0, 0, dp(8), 0);
        subRow.addView(progressBar, pbLp);

        statusView = new TextView(this);
        statusView.setText("Connecting...");
        statusView.setTextSize(13f);
        statusView.setTextColor(colorTextMuted);
        subRow.addView(statusView);
        titleCol.addView(subRow);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        headphoneBtn = makePillButton("Device", false);
        headphoneBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showHeadphonePicker();
            }
        });
        header.addView(headphoneBtn);
        card.addView(header);

        // Divider spacing
        View spacer = new View(this);
        card.addView(spacer, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(14)));

        ScrollView scroll = new ScrollView(this);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);
        card.addView(scroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Footer actions
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.setMargins(0, dp(10), 0, 0);

        orderBtn = makePillButton("Order", false);
        orderBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pendingMacKey != null || latestDevices == null || latestDevices.isEmpty()) return;
                editOrderMode = !editOrderMode;
                orderBtn.setText(editOrderMode ? "Done" : "Order");
                refreshBtn.setEnabled(!editOrderMode);
                headphoneBtn.setEnabled(!editOrderMode);
                renderDevices(latestDevices);
            }
        });
        actions.addView(orderBtn);

        View flexGap = new View(this);
        actions.addView(flexGap, new LinearLayout.LayoutParams(0, 1, 1f));

        refreshBtn = makePillButton("Refresh", false);
        refreshBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestListAsync(true);
            }
        });
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        refLp.setMargins(0, 0, dp(8), 0);
        actions.addView(refreshBtn, refLp);

        Button closeBtn = makePillButton("Close", true);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        actions.addView(closeBtn);
        card.addView(actions, actLp);

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        backdrop.addView(card, cardLp);
        setContentView(backdrop);

        client.setListener(new SoundcoreClient.Listener() {
            @Override
            public void onDevicesUpdated(final List<SoundcoreClient.PairedDevice> devices) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        handleDevicesUpdated(devices);
                    }
                });
            }

            @Override
            public void onDisconnected(final String reason) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        pendingMacKey = null;
                        handler.removeCallbacks(pendingTimeoutRunnable);
                        handler.removeCallbacks(backupPollRunnable);
                        progressBar.setVisibility(View.GONE);
                        setControlsEnabled(true);
                        if (latestDevices != null) {
                            renderDevices(latestDevices);
                        }
                        statusView.setText("Disconnected — tap Refresh");
                    }
                });
            }
        });

        if (checkSelfPermission(PERM_BT_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{PERM_BT_CONNECT}, REQ_BT);
        } else {
            initSelectedHeadphone();
            requestListAsync(true);
        }
    }

    private int dp(int v) {
        return Math.round(v * density);
    }

    private GradientDrawable makeRoundedBox(int bgColor, int radiusDp, int strokeDp, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(bgColor);
        gd.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) {
            gd.setStroke(dp(strokeDp), strokeColor);
        }
        return gd;
    }

    private Button makePillButton(String text, boolean accent) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(13f);
        b.setMinimumWidth(0);
        b.setPadding(dp(14), 0, dp(14), 0);
        b.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)));
        if (accent) {
            b.setBackground(makeRoundedBox(colorAccent, 19, 0, 0));
            b.setTextColor(darkMode ? 0xFF042F2E : 0xFFFFFFFF);
            b.setTypeface(Typeface.DEFAULT_BOLD);
        } else {
            b.setBackground(makeRoundedBox(colorRowBg, 19, 1, colorRowBorder));
            b.setTextColor(colorTextPrimary);
        }
        return b;
    }

    private void setControlsEnabled(boolean enabled) {
        orderBtn.setEnabled(enabled);
        refreshBtn.setEnabled(enabled && !editOrderMode);
        headphoneBtn.setEnabled(enabled && !editOrderMode);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_BT && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            headphoneBtn.setEnabled(true);
            refreshBtn.setEnabled(true);
            initSelectedHeadphone();
            requestListAsync(true);
        } else {
            progressBar.setVisibility(View.GONE);
            headphoneBtn.setEnabled(false);
            refreshBtn.setEnabled(false);
            statusView.setText("Bluetooth permission required");
        }
    }

    private void initSelectedHeadphone() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String savedMac = prefs.getString(PREF_SELECTED_MAC, "");
        BluetoothDevice target = SoundcoreClient.findDevice(getBtAdapter(), savedMac);
        if (target != null) {
            selectedHeadphoneMac = target.getAddress();
            selectedHeadphoneName = target.getName() != null ? target.getName() : selectedHeadphoneMac;
        } else {
            selectedHeadphoneMac = null;
            selectedHeadphoneName = "Soundcore Dual";
        }
        titleView.setText(selectedHeadphoneName);
        loadSavedOrder();
    }

    private void showHeadphonePicker() {
        if (checkSelfPermission(PERM_BT_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            statusView.setText("Bluetooth permission required");
            return;
        }
        BluetoothAdapter adapter = getBtAdapter();
        final List<BluetoothDevice> candidates = SoundcoreClient.listCandidateDevices(adapter);
        if (candidates.isEmpty()) {
            statusView.setText("No paired Bluetooth devices found");
            return;
        }
        CharSequence[] labels = new CharSequence[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            BluetoothDevice d = candidates.get(i);
            String name = d.getName() != null ? d.getName() : d.getAddress();
            boolean isCurrent = d.getAddress().equalsIgnoreCase(selectedHeadphoneMac);
            labels[i] = (isCurrent ? "✓ " : "") + name;
        }
        if (pickerDialog != null && pickerDialog.isShowing()) {
            pickerDialog.dismiss();
        }
        pickerDialog = new AlertDialog.Builder(this)
            .setTitle("Select Soundcore Device")
            .setItems(labels, new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    BluetoothDevice chosen = candidates.get(which);
                    selectedHeadphoneMac = chosen.getAddress();
                    selectedHeadphoneName = chosen.getName() != null ? chosen.getName() : selectedHeadphoneMac;
                    getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        .edit()
                        .putString(PREF_SELECTED_MAC, selectedHeadphoneMac)
                        .apply();
                    titleView.setText(selectedHeadphoneName);
                    latestDevices = null;
                    rowCache.clear();
                    listContainer.removeAllViews();
                    loadSavedOrder();
                    executor.execute(new Runnable() {
                        @Override
                        public void run() {
                            client.close();
                        }
                    });
                    requestListAsync(true);
                }
            })
            .setOnDismissListener(new DialogInterface.OnDismissListener() {
                @Override
                public void onDismiss(DialogInterface dialog) {
                    if (pickerDialog == dialog) {
                        pickerDialog = null;
                    }
                }
            })
            .show();
    }

    private String orderPrefKey() {
        String suffix = selectedHeadphoneMac != null ? selectedHeadphoneMac.replace(":", "") : "default";
        return PREF_ORDER_PREFIX + suffix;
    }

    private void loadSavedOrder() {
        savedOrder.clear();
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String raw = prefs.getString(orderPrefKey(), "");
        if (raw != null && !raw.isEmpty()) {
            for (String part : raw.split(",")) {
                String k = part.trim();
                if (!k.isEmpty() && !savedOrder.contains(k)) {
                    savedOrder.add(k);
                }
            }
        }
    }

    private void persistSavedOrder() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < savedOrder.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(savedOrder.get(i));
        }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(orderPrefKey(), sb.toString())
            .apply();
    }

    private List<SoundcoreClient.PairedDevice> orderDevices(List<SoundcoreClient.PairedDevice> devices) {
        Map<String, SoundcoreClient.PairedDevice> byKey = new HashMap<>();
        for (SoundcoreClient.PairedDevice d : devices) {
            byKey.put(d.macKey, d);
        }
        boolean orderDirty = false;
        for (SoundcoreClient.PairedDevice d : devices) {
            if (!savedOrder.contains(d.macKey)) {
                savedOrder.add(d.macKey);
                orderDirty = true;
            }
        }
        if (orderDirty) {
            persistSavedOrder();
        }
        List<SoundcoreClient.PairedDevice> ordered = new ArrayList<>();
        for (String key : savedOrder) {
            SoundcoreClient.PairedDevice d = byKey.get(key);
            if (d != null) ordered.add(d);
        }
        return ordered;
    }

    private BluetoothAdapter getBtAdapter() {
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        return bm != null ? bm.getAdapter() : null;
    }

    private void requestListAsync(boolean showSpinner) {
        if (showSpinner) {
            progressBar.setVisibility(View.VISIBLE);
            statusView.setText("Syncing dual connections...");
        }
        final BluetoothAdapter adapter = getBtAdapter();
        final String targetMac = selectedHeadphoneMac;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    client.requestDeviceList(adapter, targetMac);
                } catch (final Exception e) {
                    client.close();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pendingMacKey = null;
                            handler.removeCallbacks(pendingTimeoutRunnable);
                            handler.removeCallbacks(backupPollRunnable);
                            progressBar.setVisibility(View.GONE);
                            setControlsEnabled(true);
                            if (latestDevices != null) {
                                renderDevices(latestDevices);
                            }
                            statusView.setText(e.getMessage() != null ? e.getMessage() : "Connection failed");
                        }
                    });
                }
            }
        });
    }

    private void handleDevicesUpdated(List<SoundcoreClient.PairedDevice> devices) {
        latestDevices = devices;
        if (pendingMacKey != null) {
            for (SoundcoreClient.PairedDevice d : devices) {
                if (d.macKey.equals(pendingMacKey) && d.connected == pendingTargetConnect) {
                    pendingMacKey = null;
                    handler.removeCallbacks(pendingTimeoutRunnable);
                    handler.removeCallbacks(backupPollRunnable);
                    break;
                }
            }
        }
        if (pendingMacKey == null) {
            progressBar.setVisibility(View.GONE);
            setControlsEnabled(true);
        }
        renderDevices(devices);
    }

    private void moveDevice(String macKey, int delta) {
        if (latestDevices == null) return;
        List<SoundcoreClient.PairedDevice> visible = orderDevices(latestDevices);
        int visibleIdx = -1;
        for (int i = 0; i < visible.size(); i++) {
            if (visible.get(i).macKey.equals(macKey)) {
                visibleIdx = i;
                break;
            }
        }
        int targetVisibleIdx = visibleIdx + delta;
        if (visibleIdx < 0 || targetVisibleIdx < 0 || targetVisibleIdx >= visible.size()) {
            return;
        }
        String otherKey = visible.get(targetVisibleIdx).macKey;
        int posA = savedOrder.indexOf(macKey);
        int posB = savedOrder.indexOf(otherKey);
        if (posA >= 0 && posB >= 0) {
            Collections.swap(savedOrder, posA, posB);
            persistSavedOrder();
            rowCache.clear();
            renderDevices(latestDevices);
        }
    }

    private void renderDevices(List<SoundcoreClient.PairedDevice> rawDevices) {
        if (rawDevices.isEmpty()) {
            statusView.setText("No paired devices returned");
            return;
        }

        List<SoundcoreClient.PairedDevice> devices = orderDevices(rawDevices);

        if (editOrderMode) {
            statusView.setText("Reorder mode • tap ↑ / ↓, then Done");
            listContainer.removeAllViews();
            rowCache.clear();
            lastRenderedEditMode = true;

            for (int i = 0; i < devices.size(); i++) {
                final SoundcoreClient.PairedDevice dev = devices.get(i);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(10), dp(10), dp(10));
                row.setBackground(makeRoundedBox(colorRowBg, 14, 1, colorRowBorder));
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.setMargins(0, 0, 0, dp(8));

                TextView title = new TextView(this);
                title.setText(dev.name);
                title.setTextSize(15f);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                title.setTextColor(colorTextPrimary);
                row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                Button upBtn = makeArrowButton("↑", i > 0);
                upBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        moveDevice(dev.macKey, -1);
                    }
                });
                LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(dp(40), dp(36));
                uLp.setMargins(0, 0, dp(6), 0);
                row.addView(upBtn, uLp);

                Button downBtn = makeArrowButton("↓", i < devices.size() - 1);
                downBtn.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        moveDevice(dev.macKey, 1);
                    }
                });
                row.addView(downBtn, new LinearLayout.LayoutParams(dp(40), dp(36)));

                listContainer.addView(row, rLp);
            }
            return;
        }

        int connCount = 0;
        for (SoundcoreClient.PairedDevice d : devices) {
            if (d.connected) connCount++;
        }
        if (pendingMacKey == null) {
            statusView.setText(connCount + " connected • tap to toggle");
        }

        boolean structureChanged = lastRenderedEditMode || (rowCache.size() != devices.size());
        if (!structureChanged) {
            for (SoundcoreClient.PairedDevice d : devices) {
                if (!rowCache.containsKey(d.macKey)) {
                    structureChanged = true;
                    break;
                }
            }
        }
        lastRenderedEditMode = false;

        if (structureChanged) {
            listContainer.removeAllViews();
            rowCache.clear();

            for (SoundcoreClient.PairedDevice dev : devices) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(14), dp(12), dp(14), dp(12));
                row.setBackground(makeRoundedBox(colorRowBg, 14, 1, colorRowBorder));
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.setMargins(0, 0, 0, dp(8));

                View dot = new View(this);
                LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(9), dp(9));
                dotLp.setMargins(0, 0, dp(12), 0);
                row.addView(dot, dotLp);

                LinearLayout labels = new LinearLayout(this);
                labels.setOrientation(LinearLayout.VERTICAL);

                TextView title = new TextView(this);
                title.setText(dev.name);
                title.setTextSize(15f);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                title.setTextColor(colorTextPrimary);
                labels.addView(title);

                TextView sub = new TextView(this);
                sub.setTextSize(12f);
                labels.addView(sub);

                row.addView(labels, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                FrameLayout track = new FrameLayout(this);
                LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(dp(46), dp(26));
                View thumb = new View(this);
                track.addView(thumb, new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER_VERTICAL));
                row.addView(track, trLp);

                RowViews rv = new RowViews();
                rv.row = row;
                rv.dot = dot;
                rv.subtitle = sub;
                rv.switchTrack = track;
                rv.switchThumb = thumb;
                rowCache.put(dev.macKey, rv);
                listContainer.addView(row, rLp);
            }
        }

        for (final SoundcoreClient.PairedDevice dev : devices) {
            RowViews rv = rowCache.get(dev.macKey);
            if (rv == null) continue;

            boolean isThisPending = dev.macKey.equals(pendingMacKey);
            boolean anyPending = (pendingMacKey != null);

            rv.row.setEnabled(!anyPending);
            rv.row.setAlpha(isThisPending ? 0.85f : (anyPending ? 0.55f : 1.0f));

            int trackColor;
            int thumbColor;
            boolean on = isThisPending ? pendingTargetConnect : dev.connected;

            if (isThisPending) {
                rv.dot.setBackground(makeRoundedBox(colorPending, 5, 0, 0));
                rv.subtitle.setText(pendingTargetConnect ? "Connecting..." : "Disconnecting...");
                rv.subtitle.setTextColor(colorPending);
                trackColor = colorPending;
                thumbColor = 0xFFFFFFFF;
            } else if (dev.connected) {
                rv.dot.setBackground(makeRoundedBox(colorAccent, 5, 0, 0));
                rv.subtitle.setText("Connected");
                rv.subtitle.setTextColor(colorAccent);
                trackColor = colorAccent;
                thumbColor = darkMode ? 0xFF042F2E : 0xFFFFFFFF;
            } else {
                rv.dot.setBackground(makeRoundedBox(colorTextMuted, 5, 0, 0));
                rv.subtitle.setText("Disconnected");
                rv.subtitle.setTextColor(colorTextMuted);
                trackColor = darkMode ? 0xFF374151 : 0xFFCBD5E1;
                thumbColor = darkMode ? 0xFFD1D5DB : 0xFFFFFFFF;
            }

            rv.switchTrack.setBackground(makeRoundedBox(trackColor, 13, 0, 0));
            rv.switchThumb.setBackground(makeRoundedBox(thumbColor, 10, 0, 0));
            FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER_VERTICAL);
            tLp.setMargins(on ? dp(23) : dp(3), 0, 0, 0);
            rv.switchThumb.setLayoutParams(tLp);

            rv.row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    toggleDevice(dev);
                }
            });
        }
    }

    private Button makeArrowButton(String arrow, boolean enabled) {
        Button b = new Button(this);
        b.setText(arrow);
        b.setTextSize(15f);
        b.setMinimumWidth(0);
        b.setPadding(0, 0, 0, 0);
        b.setEnabled(enabled);
        b.setAlpha(enabled ? 1.0f : 0.35f);
        b.setBackground(makeRoundedBox(colorSurface, 10, 1, colorRowBorder));
        b.setTextColor(colorTextPrimary);
        return b;
    }

    private void toggleDevice(final SoundcoreClient.PairedDevice dev) {
        if (pendingMacKey != null || editOrderMode) return;

        pendingMacKey = dev.macKey;
        pendingTargetConnect = !dev.connected;
        progressBar.setVisibility(View.VISIBLE);
        setControlsEnabled(false);
        statusView.setText((pendingTargetConnect ? "Connecting " : "Disconnecting ") + dev.name + "...");
        if (latestDevices != null) {
            renderDevices(latestDevices);
        }

        handler.removeCallbacks(pendingTimeoutRunnable);
        handler.removeCallbacks(backupPollRunnable);
        handler.postDelayed(backupPollRunnable, 3000L);
        handler.postDelayed(pendingTimeoutRunnable, TOGGLE_TIMEOUT_MS);

        final BluetoothAdapter adapter = getBtAdapter();
        final String targetMac = selectedHeadphoneMac;
        final byte[] macBytes = dev.macBytes;
        final boolean targetConnect = pendingTargetConnect;
        executor.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    client.setDeviceConnected(adapter, targetMac, macBytes, targetConnect);
                } catch (final Exception e) {
                    client.close();
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            pendingMacKey = null;
                            handler.removeCallbacks(pendingTimeoutRunnable);
                            handler.removeCallbacks(backupPollRunnable);
                            progressBar.setVisibility(View.GONE);
                            setControlsEnabled(true);
                            statusView.setText("Error: " + e.getMessage());
                            if (latestDevices != null) renderDevices(latestDevices);
                        }
                    });
                }
            }
        });
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (pickerDialog != null && pickerDialog.isShowing()) {
            pickerDialog.dismiss();
        }
        pickerDialog = null;
        client.setListener(null);
        Thread closeThread = new Thread(new Runnable() {
            @Override
            public void run() {
                client.close();
            }
        }, "SoundcoreClose");
        closeThread.setDaemon(true);
        closeThread.start();
        executor.shutdownNow();
    }
}
