package com.defha.ibaatha;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.wifi.p2p.WifiP2pDevice;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * «ابعتها» main UI. Simple surface: Send / Receive big buttons, connection
 * methods as clear layers with fallbacks, Arabic error cards.
 */
public class MainActivity extends Activity {
    private static final int SCR_HOME = 0, SCR_PICK = 1, SCR_DEVICE = 2, SCR_RECEIVE = 3,
            SCR_TRANSFER = 4, SCR_HISTORY = 5, SCR_SETTINGS = 6, SCR_BROWSER = 7, SCR_LANG = 8;
    private int screen = SCR_HOME;

    private TransferManager mgr;

    // selection
    private final List<Model.SendItem> selectedItems = new ArrayList<>();
    private final List<Pickers.Entry> selectedApps = new ArrayList<>();
    private final List<Pickers.Entry> selectedContacts = new ArrayList<>();
    private int pickTab = Model.KIND_IMAGE; // files=-1, apps=90, contacts=91, text=92
    private static final int TAB_FILES = -1, TAB_APPS = 90, TAB_CONTACTS = 91, TAB_TEXT = 92;
    private List<Pickers.Entry> pickEntries = new ArrayList<>();
    private String pickSearch = "";
    private boolean showSystemApps = false;
    private String textDraft = "";

    // device screen
    private String deviceMethod = "nearby";
    private NetLayers.NsdBrowser nsdBrowser;
    private List<NetLayers.NearbyDevice> nearbyDevices = new ArrayList<>();
    private List<WifiP2pDevice> directPeers = new ArrayList<>();
    private List<BluetoothDevice> btFound = new ArrayList<>();
    private BroadcastReceiver btReceiver;
    private String manualIp = "", manualCode = "", hotspotSsidIn = "", hotspotPassIn = "",
            hotspotHostIn = "", hotspotCodeIn = "";
    private boolean directSending = false;
    private String pendingDirectCode = "";

    // retry
    private TransferManager.ConnectionFactory lastFactory;
    private String lastCode = "", lastMethod = "", lastHost = null;
    private int lastPort = NetLayers.TCP_PORT;
    private List<Model.SendItem> lastItems;

    private int historyTab = 0; // 0 received 1 sent 2 incomplete
    private boolean offerDialogShowing = false;
    private LinearLayout dynamicArea;
    private TextView pickSummary;
    private ProgressBar transferBar;
    private TextView transferTitle, transferDetail;
    private final List<TextView> transferRowDetails = new ArrayList<>();
    private final List<ProgressBar> transferRowBars = new ArrayList<>();
    private int lastTransferState = -1;
    private int lastTransferRowCount = -1;
    private String lastBrowserNote = null;

    private static final int REQ_PICK_FILES = 101, REQ_PICK_FOLDER = 102, REQ_SCAN = 103,
            REQ_PERM = 104;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Store.init(this);
        mgr = TransferManager.get(this);
        mgr.setCallback(new TransferManager.Callback() {
            public void onUpdate() { onManagerUpdate(); }
        });
        if (Store.firstRun()) {
            showLanguage();
        } else {
            handleShareIntent(getIntent());
            if (screen == SCR_HOME) showHome();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleShareIntent(intent);
    }

    @Override
    protected void onDestroy() {
        stopDiscoveryHelpers();
        super.onDestroy();
    }

    private void onManagerUpdate() {
        if (mgr.incomingOffer != null && !offerDialogShowing) {
            showIncomingOfferDialog();
        }
        boolean active = mgr.state == TransferManager.ST_TRANSFERRING
                || mgr.state == TransferManager.ST_PAUSED
                || mgr.state == TransferManager.ST_CONNECTING
                || mgr.state == TransferManager.ST_RECONNECTING;
        if (screen == SCR_TRANSFER) {
            int rowCount;
            synchronized (mgr.rows) { rowCount = mgr.rows.size(); }
            if (mgr.state != lastTransferState || rowCount != lastTransferRowCount
                    || mgr.state == TransferManager.ST_DONE_OK
                    || mgr.state == TransferManager.ST_DONE_FAIL) {
                if (mgr.state != lastTransferState || rowCount != lastTransferRowCount) {
                    showTransfer();
                } else {
                    updateTransferInPlace();
                }
            } else {
                updateTransferInPlace();
            }
        } else if (screen == SCR_RECEIVE && active && mgr.incomingOffer == null) {
            showTransfer();
        } else if (screen == SCR_BROWSER) {
            if (lastBrowserNote == null || !lastBrowserNote.equals(mgr.browserNote)) {
                lastBrowserNote = mgr.browserNote;
                showBrowser();
            }
        } else if (active && screen != SCR_RECEIVE && screen != SCR_BROWSER) {
            if (!mgr.sending || screen == SCR_DEVICE) showTransfer();
        }
    }

    private void updateTransferInPlace() {
        if (transferBar == null) { showTransfer(); return; }
        int percent = mgr.overallTotal > 0
                ? (int) (mgr.overallDone * 1000 / mgr.overallTotal) : 0;
        transferBar.setProgress(Math.min(percent, 1000));
        if (transferDetail != null) {
            transferDetail.setText((percent / 10) + "% • "
                    + Model.humanSize(mgr.overallDone) + " / " + Model.humanSize(mgr.overallTotal)
                    + " • " + I18n.t("speed") + " " + Model.humanSize(mgr.speedBps) + "/s"
                    + " • " + I18n.t("eta") + " " + Ui.etaText(mgr.etaSec));
        }
        List<TransferManager.FileRow> snapshot;
        synchronized (mgr.rows) { snapshot = new ArrayList<>(mgr.rows); }
        for (int i = 0; i < snapshot.size() && i < transferRowDetails.size(); i++) {
            TransferManager.FileRow row = snapshot.get(i);
            TextView detail = transferRowDetails.get(i);
            if (detail != null) {
                String text = Model.humanSize(row.done) + " / " + Model.humanSize(row.size);
                if ("already".equals(row.status)) text += " • " + I18n.t("already_there");
                if ("skipped".equals(row.status)) text += " • " + I18n.t("skipped_conflict");
                if (!row.path.isEmpty()) text += "\n" + row.path;
                detail.setText(text);
            }
            ProgressBar bar = i < transferRowBars.size() ? transferRowBars.get(i) : null;
            if (bar != null && row.size > 0) {
                bar.setProgress((int) (row.done * 1000 / row.size));
                bar.setVisibility(row.done < row.size ? View.VISIBLE : View.GONE);
            }
        }
    }

    // ================= generic scaffolding =================
    private LinearLayout page(String title, boolean showBack) {
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 14), Ui.dp(this, 18), Ui.dp(this, 24));
        LinearLayout header = Ui.row(this);
        if (showBack) {
            Button back = Ui.button(this, I18n.arabic ? "‹ " + I18n.t("back") : I18n.t("back") + " ›", false);
            back.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { onBackPressed(); }
            });
            header.addView(back);
            View spacer = new View(this);
            header.addView(spacer, new LinearLayout.LayoutParams(Ui.dp(this, 10), 1));
        }
        TextView t = Ui.text(this, title, 24, Ui.text(this), true);
        header.addView(t, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(header);
        Ui.addSpacer(this, root, 10);
        setContentView(Ui.scroll(this, root));
        dynamicArea = root;
        return root;
    }

    private void refreshDynamic() {
        if (screen == SCR_TRANSFER) showTransfer();
        else if (screen == SCR_RECEIVE) showReceive();
        else if (screen == SCR_BROWSER) showBrowser();
    }

    private Button chip(String label, boolean active, View.OnClickListener click) {
        Button b = Ui.button(this, label, active);
        b.setTextSize(14);
        b.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        return b;
    }

    private HorizontalScrollView chipRow(List<Button> chips) {
        LinearLayout row = Ui.row(this);
        for (Button b : chips) row.addView(b);
        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setLayoutDirection(I18n.arabic ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        hsv.addView(row);
        return hsv;
    }

    private EditText input(String hint, String value, boolean numeric) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setText(value);
        et.setTextColor(Ui.text(this));
        et.setHintTextColor(Ui.muted(this));
        et.setBackground(Ui.round(Ui.surface2(this), 14, this));
        et.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), Ui.dp(this, 12));
        et.setTextSize(16);
        if (numeric) et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        et.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        et.setTextDirection(View.TEXT_DIRECTION_LTR);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 5), 0, Ui.dp(this, 5));
        et.setLayoutParams(lp);
        return et;
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private void errorCard(LinearLayout parent, String errorKey, final String detail) {
        LinearLayout card = Ui.card(this);
        card.setBackground(Ui.round(Ui.dark(this) ? 0xFF3A1F2A : 0xFFFFE9EC, 20, this));
        card.addView(Ui.text(this, "⚠ " + I18n.t("error_title"), 17, Ui.danger(), true));
        Ui.addSpacer(this, card, 6);
        card.addView(Ui.text(this, I18n.t(errorKey == null || errorKey.isEmpty() ? "err_generic" : errorKey),
                15, Ui.text(this), false));
        if (detail != null && !detail.isEmpty()) {
            Ui.addSpacer(this, card, 8);
            Button copy = Ui.button(this, I18n.t("copy_details"), false);
            copy.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { copyToClipboard(detail); }
            });
            card.addView(copy);
        }
        parent.addView(card);
    }

    private void copyToClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("ibaatha", text));
        toast(I18n.t("copied"));
    }

    private String clipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm.hasPrimaryClip() && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                return cs == null ? "" : cs.toString();
            }
        } catch (Exception ignored) {}
        return "";
    }

    // ================= language first run =================
    private void showLanguage() {
        screen = SCR_LANG;
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));
        root.setPadding(Ui.dp(this, 24), Ui.dp(this, 60), Ui.dp(this, 24), Ui.dp(this, 24));
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView logo = Ui.text(this, "ابعتها", 44, Ui.accent(), true);
        logo.setGravity(Gravity.CENTER);
        root.addView(logo);
        Ui.addSpacer(this, root, 8);
        TextView sub = Ui.text(this, "Ibaatha", 20, Ui.muted(this), false);
        sub.setGravity(Gravity.CENTER);
        root.addView(sub);
        Ui.addSpacer(this, root, 36);
        Button ar = Ui.button(this, "العربية", true);
        ar.setTextSize(20);
        ar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { Store.setLang("ar"); mgr.refreshDestStore(); showHome(); }
        });
        root.addView(ar, fullWidth());
        Ui.addSpacer(this, root, 12);
        Button en = Ui.button(this, "English", false);
        en.setTextSize(20);
        en.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { Store.setLang("en"); mgr.refreshDestStore(); showHome(); }
        });
        root.addView(en, fullWidth());
        setContentView(Ui.scroll(this, root));
    }

    private LinearLayout.LayoutParams fullWidth() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    // ================= home =================
    private void showHome() {
        screen = SCR_HOME;
        stopDiscoveryHelpers();
        LinearLayout root = Ui.column(this);
        root.setBackgroundColor(Ui.bg(this));
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 22), Ui.dp(this, 18), Ui.dp(this, 24));

        LinearLayout header = Ui.row(this);
        LinearLayout titles = Ui.column(this);
        titles.addView(Ui.text(this, I18n.t("app_name"), 34, Ui.text(this), true));
        titles.addView(Ui.text(this, I18n.t("tagline"), 14, Ui.muted(this), false));
        header.addView(titles, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button settings = Ui.button(this, "⚙", false);
        settings.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showSettings(); }
        });
        header.addView(settings);
        root.addView(header);
        Ui.addSpacer(this, root, 18);

        // status card
        LinearLayout status = Ui.card(this);
        String ip = NetLayers.localIp();
        String statusText;
        if (mgr.state == TransferManager.ST_RECEIVING) {
            statusText = "● " + I18n.t("receive_ready") + " • " + Store.deviceName();
        } else if (mgr.browserActive()) {
            statusText = "● " + I18n.t("method_browser") + " • " + mgr.browserUrl;
        } else if (ip != null) {
            statusText = "● " + Store.deviceName() + " • " + ip;
        } else {
            statusText = "○ " + I18n.t("err_no_wifi");
        }
        status.addView(Ui.text(this, statusText, 15, Ui.text(this), true));
        status.addView(Ui.text(this, I18n.t("save_to") + ": " + mgr.destStore().displayBasePath()
                + " • " + I18n.t("free_space") + ": " + Model.humanSize(mgr.destStore().freeSpace()),
                13, Ui.muted(this), false));
        root.addView(status);
        Ui.addSpacer(this, root, 10);

        Button send = bigAction(I18n.t("send"), I18n.t("send_sub"), true);
        send.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!mgr.sending) { mgr.stopReceiving(); mgr.stopBrowser(); }
                showPick();
            }
        });
        root.addView(send, fullWidth());
        Ui.addSpacer(this, root, 14);
        Button receive = bigAction(I18n.t("receive"), I18n.t("receive_sub"), false);
        receive.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showReceive(); }
        });
        root.addView(receive, fullWidth());
        Ui.addSpacer(this, root, 14);
        Button history = Ui.button(this, "🕘 " + I18n.t("history"), false);
        history.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showHistory(); }
        });
        root.addView(history, fullWidth());

        // recent devices quick send hint
        List<Store.Recent> recents = Store.recents();
        if (!recents.isEmpty()) {
            Ui.addSpacer(this, root, 16);
            root.addView(Ui.text(this, I18n.t("recent_devices"), 16, Ui.text(this), true));
            for (int i = 0; i < Math.min(3, recents.size()); i++) {
                final Store.Recent r = recents.get(i);
                LinearLayout card = Ui.card(this);
                card.addView(Ui.text(this, (r.favorite ? "★ " : "") + r.name, 16, Ui.text(this), true));
                card.addView(Ui.text(this, r.host + ":" + r.port + " • " + methodLabel(r.method),
                        13, Ui.muted(this), false));
                root.addView(card);
            }
        }
        setContentView(Ui.scroll(this, root));
        dynamicArea = root;
    }

    private Button bigAction(String title, String subtitle, boolean primary) {
        Button b = Ui.button(this, title + "\n" + subtitle, primary);
        b.setTextSize(22);
        b.setPadding(Ui.dp(this, 20), Ui.dp(this, 26), Ui.dp(this, 20), Ui.dp(this, 26));
        if (!primary) b.setBackground(Ui.gradient(this, Ui.accent2(), 0xFF00A3C2, 20));
        if (!primary) b.setTextColor(0xFFFFFFFF);
        return b;
    }

    private String methodLabel(String method) {
        if (method == null) return "";
        switch (method) {
            case "lan": return I18n.t("method_label_lan");
            case "direct": return I18n.t("method_label_direct");
            case "hotspot": return I18n.t("method_label_hotspot");
            case "bluetooth": return I18n.t("method_label_bt");
            case "browser": return I18n.t("method_label_browser");
            default: return method;
        }
    }

    // ================= pick content =================
    private int selectionCount() {
        return selectedItems.size() + selectedApps.size() + selectedContacts.size();
    }

    private long selectionSize() {
        long total = 0;
        for (Model.SendItem it : selectedItems) total += it.size;
        for (Pickers.Entry e : selectedApps) total += e.size;
        return total;
    }

    private List<Model.SendItem> expandSelection() {
        List<Model.SendItem> items = new ArrayList<>(selectedItems);
        for (Pickers.Entry app : selectedApps) items.addAll(Pickers.appItems(app));
        if (!selectedContacts.isEmpty()) {
            final byte[] vcf = Pickers.buildVcf(this, selectedContacts);
            String name = selectedContacts.size() == 1
                    ? Model.sanitizeName(selectedContacts.get(0).name) + ".vcf"
                    : (I18n.arabic ? "جهات الاتصال.vcf" : "contacts.vcf");
            Model.SendItem it = new Model.SendItem(name, vcf.length, new Model.Source() {
                public InputStream open() { return new java.io.ByteArrayInputStream(vcf); }
            });
            it.mime = "text/x-vcard";
            it.kind = Model.KIND_CONTACT;
            items.add(it);
        }
        return items;
    }

    private void showPick() {
        screen = SCR_PICK;
        LinearLayout root = page(I18n.t("choose_content"), true);
        List<Button> chips = new ArrayList<>();
        chips.add(chip(I18n.t("tab_files"), pickTab == TAB_FILES, tabClick(TAB_FILES)));
        chips.add(chip(I18n.t("tab_images"), pickTab == Model.KIND_IMAGE, tabClick(Model.KIND_IMAGE)));
        chips.add(chip(I18n.t("tab_videos"), pickTab == Model.KIND_VIDEO, tabClick(Model.KIND_VIDEO)));
        chips.add(chip(I18n.t("tab_audio"), pickTab == Model.KIND_AUDIO, tabClick(Model.KIND_AUDIO)));
        chips.add(chip(I18n.t("tab_apps"), pickTab == TAB_APPS, tabClick(TAB_APPS)));
        chips.add(chip(I18n.t("tab_contacts"), pickTab == TAB_CONTACTS, tabClick(TAB_CONTACTS)));
        chips.add(chip(I18n.t("tab_text"), pickTab == TAB_TEXT, tabClick(TAB_TEXT)));
        root.addView(chipRow(chips));
        Ui.addSpacer(this, root, 8);

        // selection summary + next
        LinearLayout summary = Ui.card(this);
        pickSummary = Ui.text(this, I18n.t("selected") + ": " + selectionCount()
                + " • " + Model.humanSize(selectionSize()), 16, Ui.text(this), true);
        summary.addView(pickSummary);
        Ui.addSpacer(this, summary, 8);
        LinearLayout actions = Ui.row(this);
        Button next = Ui.button(this, I18n.t("next_device"), true);
        next.setEnabled(selectionCount() > 0);
        next.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showDevice(); }
        });
        actions.addView(next, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button clear = Ui.dangerButton(this, I18n.t("clear"));
        clear.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                selectedItems.clear(); selectedApps.clear(); selectedContacts.clear();
                showPick();
            }
        });
        actions.addView(clear);
        summary.addView(actions);
        root.addView(summary);

        if (pickTab == TAB_FILES) buildFilesTab(root);
        else if (pickTab == TAB_TEXT) buildTextTab(root);
        else if (pickTab == TAB_APPS) buildAppsTab(root);
        else if (pickTab == TAB_CONTACTS) buildContactsTab(root);
        else buildMediaTab(root, pickTab);
    }

    private View.OnClickListener tabClick(final int tab) {
        return new View.OnClickListener() {
            public void onClick(View v) {
                pickTab = tab;
                pickSearch = "";
                showPick();
            }
        };
    }

    private void buildFilesTab(LinearLayout root) {
        Button pick = Ui.button(this, "📂 " + I18n.t("pick_files"), true);
        pick.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(i, REQ_PICK_FILES);
            }
        });
        root.addView(pick, fullWidth());
        Ui.addSpacer(this, root, 10);
        Button folder = Ui.button(this, "🗂 " + I18n.t("pick_folder"), false);
        folder.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(i, REQ_PICK_FOLDER);
            }
        });
        root.addView(folder, fullWidth());
        Ui.addSpacer(this, root, 12);
        if (selectedItems.isEmpty()) {
            root.addView(Ui.text(this, I18n.t("no_history"), 15, Ui.muted(this), false));
        }
        for (final Model.SendItem it : new ArrayList<>(selectedItems)) {
            root.addView(itemRow(Ui.kindIcon(it.kind, it.mime) + " " + it.name,
                    Model.humanSize(it.size) + " • " + it.relPath, true,
                    new View.OnClickListener() {
                        public void onClick(View v) { selectedItems.remove(it); showPick(); }
                    }));
        }
    }

    private void buildTextTab(LinearLayout root) {
        final EditText et = input(I18n.t("text_hint"), textDraft, false);
        et.setMinLines(4);
        et.setGravity(Gravity.TOP);
        et.setLayoutDirection(I18n.arabic ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        root.addView(et);
        Button paste = Ui.button(this, "📋 " + I18n.t("paste_clipboard"), false);
        paste.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { et.setText(clipboardText()); }
        });
        root.addView(paste, fullWidth());
        Ui.addSpacer(this, root, 8);
        Button add = Ui.button(this, I18n.t("add_text"), true);
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String text = et.getText().toString().trim();
                if (text.isEmpty()) return;
                textDraft = "";
                final byte[] bytes;
                try { bytes = text.getBytes("UTF-8"); } catch (Exception e) { return; }
                boolean link = text.startsWith("http://") || text.startsWith("https://");
                String name = link ? (I18n.arabic ? "رابط.txt" : "link.txt")
                        : (I18n.arabic ? "نص.txt" : "text.txt");
                Model.SendItem it = new Model.SendItem(name, bytes.length, new Model.Source() {
                    public InputStream open() { return new java.io.ByteArrayInputStream(bytes); }
                });
                it.mime = "text/plain";
                it.kind = Model.KIND_TEXT;
                selectedItems.add(it);
                showPick();
            }
        });
        root.addView(add, fullWidth());
    }

    private String[] mediaPermissions(int kind) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (kind == Model.KIND_IMAGE) return new String[]{Manifest.permission.READ_MEDIA_IMAGES};
            if (kind == Model.KIND_VIDEO) return new String[]{Manifest.permission.READ_MEDIA_VIDEO};
            return new String[]{Manifest.permission.READ_MEDIA_AUDIO};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private boolean hasPermissions(String[] perms) {
        for (String p : perms) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    private void permissionCard(LinearLayout root, final String[] perms) {
        LinearLayout card = Ui.card(this);
        card.addView(Ui.text(this, I18n.t("need_permission"), 16, Ui.text(this), true));
        Ui.addSpacer(this, card, 8);
        Button grant = Ui.button(this, I18n.t("grant"), true);
        grant.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { requestPermissions(perms, REQ_PERM); }
        });
        card.addView(grant, fullWidth());
        root.addView(card);
    }

    private void buildMediaTab(LinearLayout root, final int kind) {
        String[] perms = mediaPermissions(kind);
        if (!hasPermissions(perms)) { permissionCard(root, perms); return; }
        root.addView(Ui.text(this, I18n.t("loading"), 14, Ui.muted(this), false));
        final LinearLayout listArea = Ui.column(this);
        root.addView(listArea);
        Thread t = new Thread(new Runnable() {
            public void run() {
                final List<Pickers.Entry> entries = Pickers.media(MainActivity.this, kind);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (screen != SCR_PICK || pickTab != kind) return;
                        pickEntries = entries;
                        fillEntryList(listArea, entries, kind);
                    }
                });
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void buildAppsTab(LinearLayout root) {
        LinearLayout toggleRow = Ui.row(this);
        toggleRow.addView(Ui.text(this, I18n.t("system_apps"), 15, Ui.text(this), false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(this);
        sw.setChecked(showSystemApps);
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                showSystemApps = checked;
                showPick();
            }
        });
        toggleRow.addView(sw);
        root.addView(toggleRow);
        root.addView(Ui.text(this, I18n.t("loading"), 14, Ui.muted(this), false));
        final LinearLayout listArea = Ui.column(this);
        root.addView(listArea);
        final boolean includeSystem = showSystemApps;
        Thread t = new Thread(new Runnable() {
            public void run() {
                final List<Pickers.Entry> entries = Pickers.apps(MainActivity.this, includeSystem);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (screen != SCR_PICK || pickTab != TAB_APPS) return;
                        pickEntries = entries;
                        fillEntryList(listArea, entries, TAB_APPS);
                    }
                });
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private void buildContactsTab(LinearLayout root) {
        String[] perms = {Manifest.permission.READ_CONTACTS};
        if (!hasPermissions(perms)) { permissionCard(root, perms); return; }
        root.addView(Ui.text(this, I18n.t("loading"), 14, Ui.muted(this), false));
        final LinearLayout listArea = Ui.column(this);
        root.addView(listArea);
        Thread t = new Thread(new Runnable() {
            public void run() {
                final List<Pickers.Entry> entries = Pickers.contacts(MainActivity.this);
                runOnUiThread(new Runnable() {
                    public void run() {
                        if (screen != SCR_PICK || pickTab != TAB_CONTACTS) return;
                        pickEntries = entries;
                        fillEntryList(listArea, entries, TAB_CONTACTS);
                    }
                });
            }
        });
        t.setDaemon(true);
        t.start();
    }

    private boolean entrySelected(Pickers.Entry e, int tab) {
        if (tab == TAB_APPS) {
            for (Pickers.Entry a : selectedApps) if (a.packageName.equals(e.packageName)) return true;
            return false;
        }
        if (tab == TAB_CONTACTS) {
            for (Pickers.Entry c : selectedContacts) if (c.contactId == e.contactId) return true;
            return false;
        }
        for (Model.SendItem it : selectedItems) {
            if (e.uri != null && e.uri.toString().equals(it.sourceUri)) return true;
        }
        return false;
    }

    private void toggleEntry(Pickers.Entry e, int tab) {
        if (tab == TAB_APPS) {
            for (int i = selectedApps.size() - 1; i >= 0; i--) {
                if (selectedApps.get(i).packageName.equals(e.packageName)) {
                    selectedApps.remove(i);
                    return;
                }
            }
            selectedApps.add(e);
        } else if (tab == TAB_CONTACTS) {
            for (int i = selectedContacts.size() - 1; i >= 0; i--) {
                if (selectedContacts.get(i).contactId == e.contactId) {
                    selectedContacts.remove(i);
                    return;
                }
            }
            selectedContacts.add(e);
        } else {
            for (int i = selectedItems.size() - 1; i >= 0; i--) {
                if (e.uri != null && e.uri.toString().equals(selectedItems.get(i).sourceUri)) {
                    selectedItems.remove(i);
                    return;
                }
            }
            selectedItems.add(Pickers.uriItem(this, e.uri, e.name, e.kind));
        }
    }

    private void fillEntryList(final LinearLayout listArea, final List<Pickers.Entry> entries,
                               final int tab) {
        listArea.removeAllViews();
        final EditText search = input(I18n.t("search"), pickSearch, false);
        search.setLayoutDirection(I18n.arabic ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        listArea.addView(search);
        Button searchBtn = Ui.button(this, I18n.t("search"), false);
        listArea.addView(searchBtn, fullWidth());
        final LinearLayout rowsArea = Ui.column(this);
        listArea.addView(rowsArea);
        final Runnable[] renderRef = new Runnable[1];
        final Runnable render = new Runnable() {
            public void run() {
                rowsArea.removeAllViews();
                String q = pickSearch.trim().toLowerCase();
                int shown = 0;
                for (final Pickers.Entry e : entries) {
                    if (!q.isEmpty() && !e.name.toLowerCase().contains(q)
                            && !e.detail.toLowerCase().contains(q)) continue;
                    if (++shown > 300) break;
                    boolean sel = entrySelected(e, tab);
                    String detail = tab == TAB_CONTACTS ? e.detail
                            : Model.humanSize(e.size) + (e.detail.isEmpty() ? "" : " • " + e.detail);
                    LinearLayout row = itemRow(
                            (sel ? "☑ " : "☐ ") + Ui.kindIcon(e.kind, e.mime) + " " + e.name,
                            detail, sel, new View.OnClickListener() {
                                public void onClick(View v) {
                                    toggleEntry(e, tab);
                                    if (pickSummary != null) {
                                        pickSummary.setText(I18n.t("selected") + ": "
                                                + selectionCount() + " • "
                                                + Model.humanSize(selectionSize()));
                                    }
                                    if (renderRef[0] != null) renderRef[0].run();
                                }
                            });
                    // thumbnail for images/videos
                    if ((e.kind == Model.KIND_IMAGE || e.kind == Model.KIND_VIDEO) && e.uri != null) {
                        final ImageView iv = new ImageView(MainActivity.this);
                        iv.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(MainActivity.this, 52),
                                Ui.dp(MainActivity.this, 52)));
                        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        row.addView(iv, 0);
                        final Pickers.Entry entry = e;
                        Thread th = new Thread(new Runnable() {
                            public void run() {
                                final Bitmap bmp = Pickers.thumbnail(MainActivity.this, entry);
                                if (bmp != null) runOnUiThread(new Runnable() {
                                    public void run() { iv.setImageBitmap(bmp); }
                                });
                            }
                        });
                        th.setDaemon(true);
                        th.start();
                    }
                    rowsArea.addView(row);
                }
                if (shown == 0) {
                    rowsArea.addView(Ui.text(MainActivity.this, I18n.t("no_history"),
                            15, Ui.muted(MainActivity.this), false));
                }
            }
        };
        renderRef[0] = render;
        searchBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                pickSearch = search.getText().toString();
                render.run();
            }
        });
        render.run();
    }

    private LinearLayout itemRow(String title, String detail, boolean highlighted,
                                 View.OnClickListener click) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.round(highlighted ? Ui.surface2(this) : Ui.surface(this), 16, this));
        row.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        row.setLayoutParams(lp);
        LinearLayout texts = Ui.column(this);
        TextView t = Ui.text(this, title, 16, Ui.text(this), true);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        texts.addView(t);
        if (detail != null && !detail.isEmpty()) {
            TextView d = Ui.text(this, detail, 13, Ui.muted(this), false);
            d.setSingleLine(true);
            d.setEllipsize(android.text.TextUtils.TruncateAt.END);
            texts.addView(d);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (click != null) row.setOnClickListener(click);
        return row;
    }

    // ================= share intent + picker results =================
    private void handleShareIntent(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action)) {
            Uri uri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (uri != null) {
                addSharedUri(uri);
                showPick();
            } else if (text != null && !text.trim().isEmpty()) {
                textDraft = text;
                pickTab = TAB_TEXT;
                showPick();
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null && !uris.isEmpty()) {
                for (Uri uri : uris) addSharedUri(uri);
                showPick();
            }
        }
    }

    private void addSharedUri(Uri uri) {
        String mime = getContentResolver().getType(uri);
        selectedItems.add(Pickers.uriItem(this, uri, Pickers.uriName(this, uri),
                Pickers.kindForMime(mime)));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_PICK_FILES) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    uris.add(data.getClipData().getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            for (Uri uri : uris) {
                try {
                    getContentResolver().takePersistableUriPermission(uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}
                addSharedUri(uri);
            }
            showPick();
        } else if (requestCode == REQ_PICK_FOLDER) {
            final Uri tree = data.getData();
            if (tree != null) {
                try {
                    getContentResolver().takePersistableUriPermission(tree,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Exception ignored) {}
                toast(I18n.t("loading"));
                Thread t = new Thread(new Runnable() {
                    public void run() {
                        addFolderTree(tree);
                        runOnUiThread(new Runnable() {
                            public void run() { if (screen == SCR_PICK) showPick(); }
                        });
                    }
                });
                t.setDaemon(true);
                t.start();
            }
        } else if (requestCode == REQ_SCAN) {
            String result = data.getStringExtra("result");
            if (result != null) handleScannedPayload(result);
        }
    }

    private void addFolderTree(Uri treeUri) {
        try {
            String treeDocId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, treeDocId);
            String rootName = docName(treeUri, treeDocId);
            walkTree(treeUri, childrenUri, rootName, 0);
        } catch (Exception e) {
            toast(I18n.t("err_generic") + " " + e);
        }
    }

    private String docName(Uri treeUri, String docId) {
        Cursor c = null;
        try {
            Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            c = getContentResolver().query(docUri,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
        return "folder";
    }

    private void walkTree(Uri treeUri, Uri childrenUri, String prefix, int depth) {
        if (depth > 12) return;
        Cursor c = null;
        try {
            c = getContentResolver().query(childrenUri, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
            if (c == null) return;
            while (c.moveToNext()) {
                String docId = c.getString(0);
                String name = c.getString(1);
                String mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    Uri sub = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId);
                    walkTree(treeUri, sub, prefix + "/" + name, depth + 1);
                } else {
                    Uri docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
                    Model.SendItem it = Pickers.uriItem(this, docUri,
                            prefix + "/" + name, Pickers.kindForMime(mime));
                    selectedItems.add(it);
                }
            }
        } catch (Exception ignored) {
        } finally { if (c != null) c.close(); }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (screen == SCR_PICK) showPick();
        else if (screen == SCR_DEVICE) showDevice();
        else if (screen == SCR_RECEIVE) showReceive();
    }

    // ================= device / connection methods =================
    private void showDevice() {
        screen = SCR_DEVICE;
        LinearLayout root = page(I18n.t("choose_device"), true);
        root.addView(Ui.text(this, I18n.t("selected") + ": " + selectionCount()
                + " • " + Model.humanSize(selectionSize()), 15, Ui.muted(this), false));
        Ui.addSpacer(this, root, 8);
        List<Button> chips = new ArrayList<>();
        chips.add(chip(I18n.t("method_nearby"), deviceMethod.equals("nearby"), methodClick("nearby")));
        chips.add(chip(I18n.t("method_qr"), deviceMethod.equals("qr"), methodClick("qr")));
        chips.add(chip(I18n.t("method_direct"), deviceMethod.equals("direct"), methodClick("direct")));
        chips.add(chip(I18n.t("method_hotspot"), deviceMethod.equals("hotspot"), methodClick("hotspot")));
        chips.add(chip(I18n.t("method_bluetooth"), deviceMethod.equals("bluetooth"), methodClick("bluetooth")));
        chips.add(chip(I18n.t("method_browser"), deviceMethod.equals("browser"), methodClick("browser")));
        root.addView(chipRow(chips));
        Ui.addSpacer(this, root, 10);

        if (deviceMethod.equals("nearby")) buildNearby(root);
        else if (deviceMethod.equals("qr")) buildQrMethod(root);
        else if (deviceMethod.equals("direct")) buildDirect(root);
        else if (deviceMethod.equals("hotspot")) buildHotspotSend(root);
        else if (deviceMethod.equals("bluetooth")) buildBluetooth(root);
        else if (deviceMethod.equals("browser")) buildBrowserSend(root);
    }

    private View.OnClickListener methodClick(final String method) {
        return new View.OnClickListener() {
            public void onClick(View v) {
                deviceMethod = method;
                showDevice();
            }
        };
    }

    private void stopDiscoveryHelpers() {
        if (nsdBrowser != null) { nsdBrowser.stop(); nsdBrowser = null; }
        if (btReceiver != null) {
            try { unregisterReceiver(btReceiver); } catch (Exception ignored) {}
            btReceiver = null;
        }
    }

    private void buildNearby(LinearLayout root) {
        root.addView(Ui.text(this, I18n.t("searching_devices"), 14, Ui.muted(this), false));
        Ui.addSpacer(this, root, 8);
        if (nearbyDevices.isEmpty()) {
            root.addView(Ui.text(this, I18n.t("no_devices"), 15, Ui.text(this), false));
        }
        for (final NetLayers.NearbyDevice d : nearbyDevices) {
            root.addView(itemRow("📡 " + d.name, d.host + ":" + d.port, false,
                    new View.OnClickListener() {
                        public void onClick(View v) { askCodeAndSend(d.host, d.port, "lan"); }
                    }));
        }
        List<Store.Recent> recents = Store.recents();
        if (!recents.isEmpty()) {
            Ui.addSpacer(this, root, 12);
            root.addView(Ui.text(this, I18n.t("recent_devices"), 16, Ui.text(this), true));
            for (final Store.Recent r : recents) {
                LinearLayout row = itemRow((r.favorite ? "★ " : "☆ ") + r.name,
                        r.host + ":" + r.port + " • " + methodLabel(r.method), false,
                        new View.OnClickListener() {
                            public void onClick(View v) { askCodeAndSend(r.host, r.port, "lan"); }
                        });
                Button fav = Ui.button(this, r.favorite ? "★" : "☆", false);
                fav.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { Store.toggleFavorite(r); showDevice(); }
                });
                row.addView(fav);
                root.addView(row);
            }
        }
        if (nsdBrowser == null) {
            nsdBrowser = new NetLayers.NsdBrowser();
            nsdBrowser.start(this, new NetLayers.NearbyCallback() {
                public void onDevices(List<NetLayers.NearbyDevice> devices) {
                    nearbyDevices = devices;
                    if (screen == SCR_DEVICE && deviceMethod.equals("nearby")) showDevice();
                }
            });
        }
    }

    private void askCodeAndSend(final String host, final int port, final String method) {
        final EditText codeInput = input(I18n.t("pairing_code"), "", true);
        codeInput.setGravity(Gravity.CENTER);
        codeInput.setTextSize(24);
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("pairing_code"))
                .setMessage(I18n.arabic ? "أدخل الرمز الظاهر على هاتف المستقبِل"
                        : "Enter the code shown on the receiver phone")
                .setView(codeInput)
                .setPositiveButton(I18n.t("connect"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface dialog, int which) {
                        startTcpSend(host, port, codeInput.getText().toString().trim(), method);
                    }
                })
                .setNegativeButton(I18n.t("cancel"), null)
                .show();
    }

    private void startTcpSend(String host, int port, String code, String method) {
        List<Model.SendItem> items = expandSelection();
        lastFactory = TransferManager.tcpFactory(host, port);
        lastCode = code; lastMethod = method; lastHost = host; lastPort = port; lastItems = items;
        mgr.startSend(items, lastFactory, code, method, host, port);
        showTransfer();
    }

    private void buildQrMethod(LinearLayout root) {
        Button scan = Ui.button(this, "📷 " + I18n.t("scan_qr"), true);
        scan.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!hasPermissions(new String[]{Manifest.permission.CAMERA})) {
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_PERM);
                    return;
                }
                startActivityForResult(new Intent(MainActivity.this, ScanActivity.class), REQ_SCAN);
            }
        });
        root.addView(scan, fullWidth());
        Ui.addSpacer(this, root, 10);
        Button paste = Ui.button(this, "📋 " + I18n.t("paste_link"), false);
        paste.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { handleScannedPayload(clipboardText()); }
        });
        root.addView(paste, fullWidth());
        Ui.addSpacer(this, root, 16);
        root.addView(Ui.text(this, I18n.t("manual_ip"), 16, Ui.text(this), true));
        final EditText ip = input("192.168.1.5", manualIp, false);
        root.addView(ip);
        final EditText code = input(I18n.t("pairing_code"), manualCode, true);
        root.addView(code);
        Button connect = Ui.button(this, I18n.t("connect"), true);
        connect.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                manualIp = ip.getText().toString().trim();
                manualCode = code.getText().toString().trim();
                NetLayers.Payload p = NetLayers.parsePayload(manualIp);
                if (p != null && "connect".equals(p.kind)) {
                    startTcpSend(p.host, p.port, manualCode, "lan");
                } else {
                    toast(I18n.t("err_connect"));
                }
            }
        });
        root.addView(connect, fullWidth());
    }

    private void handleScannedPayload(String raw) {
        NetLayers.Payload p = NetLayers.parsePayload(raw);
        if (p == null) {
            toast(I18n.arabic ? "الرمز غير معروف" : "Unrecognized code");
            return;
        }
        if ("connect".equals(p.kind)) {
            if (p.code == null || p.code.isEmpty()) {
                askCodeAndSend(p.host, p.port, "lan");
            } else {
                startTcpSend(p.host, p.port, p.code, "lan");
            }
        } else if ("hotspot".equals(p.kind)) {
            hotspotSsidIn = p.ssid; hotspotPassIn = p.pass;
            hotspotHostIn = p.host == null ? "" : p.host;
            hotspotCodeIn = p.code;
            deviceMethod = "hotspot";
            showDevice();
            joinHotspotAndSend();
        } else if ("wifi".equals(p.kind)) {
            hotspotSsidIn = p.ssid; hotspotPassIn = p.pass;
            deviceMethod = "hotspot";
            showDevice();
        } else if ("browser".equals(p.kind)) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(p.url)));
            } catch (Exception e) {
                toast(I18n.t("err_generic"));
            }
        }
    }

    private String[] directPermissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{Manifest.permission.NEARBY_WIFI_DEVICES};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private void buildDirect(LinearLayout root) {
        root.addView(Ui.text(this, I18n.t("direct_hint"), 14, Ui.muted(this), false));
        Ui.addSpacer(this, root, 8);
        String[] perms = directPermissions();
        if (!hasPermissions(perms)) { permissionCard(root, perms); return; }
        Button search = Ui.button(this, "🔍 " + I18n.t("direct_search"), true);
        search.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                mgr.wifiDirect.setCallback(new NetLayers.DirectCallback() {
                    public void onPeers(List<WifiP2pDevice> peers) {
                        directPeers = peers;
                        if (screen == SCR_DEVICE && deviceMethod.equals("direct")) showDevice();
                    }
                    public void onConnected(String groupOwnerIp, boolean isGroupOwner) {
                        if (!directSending) return;
                        directSending = false;
                        List<Model.SendItem> items = expandSelection();
                        lastItems = items; lastCode = pendingDirectCode; lastMethod = "direct";
                        if (isGroupOwner) {
                            lastFactory = TransferManager.acceptFactory(NetLayers.TCP_PORT);
                            lastHost = null;
                            mgr.startSend(items, lastFactory, pendingDirectCode, "direct", null, 0);
                        } else {
                            lastFactory = TransferManager.tcpFactory(groupOwnerIp, NetLayers.TCP_PORT);
                            lastHost = groupOwnerIp; lastPort = NetLayers.TCP_PORT;
                            mgr.startSend(items, lastFactory, pendingDirectCode, "direct",
                                    groupOwnerIp, NetLayers.TCP_PORT);
                        }
                        showTransfer();
                    }
                    public void onError(String detail) {
                        if (screen == SCR_DEVICE) {
                            toast(I18n.t("err_direct"));
                        }
                    }
                });
                mgr.wifiDirect.discover();
                toast(I18n.t("searching_devices"));
            }
        });
        root.addView(search, fullWidth());
        Ui.addSpacer(this, root, 10);
        for (final WifiP2pDevice peer : directPeers) {
            root.addView(itemRow("📶 " + peer.deviceName, peer.deviceAddress, false,
                    new View.OnClickListener() {
                        public void onClick(View v) {
                            final EditText codeInput = input(I18n.t("pairing_code"), "", true);
                            codeInput.setGravity(Gravity.CENTER);
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle(I18n.t("pairing_code"))
                                    .setView(codeInput)
                                    .setPositiveButton(I18n.t("connect"),
                                            new DialogInterface.OnClickListener() {
                                                public void onClick(DialogInterface d, int w) {
                                                    pendingDirectCode = codeInput.getText()
                                                            .toString().trim();
                                                    directSending = true;
                                                    mgr.wifiDirect.connect(peer);
                                                    toast(I18n.t("connecting"));
                                                }
                                            })
                                    .setNegativeButton(I18n.t("cancel"), null)
                                    .show();
                        }
                    }));
        }
    }

    private void buildHotspotSend(LinearLayout root) {
        root.addView(Ui.text(this, I18n.t("hotspot_join_hint"), 14, Ui.muted(this), false));
        Ui.addSpacer(this, root, 8);
        Button scan = Ui.button(this, "📷 " + I18n.t("scan_qr"), true);
        scan.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!hasPermissions(new String[]{Manifest.permission.CAMERA})) {
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_PERM);
                    return;
                }
                startActivityForResult(new Intent(MainActivity.this, ScanActivity.class), REQ_SCAN);
            }
        });
        root.addView(scan, fullWidth());
        Ui.addSpacer(this, root, 10);
        final EditText ssid = input(I18n.t("ssid"), hotspotSsidIn, false);
        root.addView(ssid);
        final EditText pass = input(I18n.t("password"), hotspotPassIn, false);
        root.addView(pass);
        final EditText host = input(I18n.t("manual_ip") + " (192.168.43.1)", hotspotHostIn, false);
        root.addView(host);
        final EditText code = input(I18n.t("pairing_code"), hotspotCodeIn, true);
        root.addView(code);
        Button join = Ui.button(this, I18n.t("join_and_send"), true);
        join.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                hotspotSsidIn = ssid.getText().toString().trim();
                hotspotPassIn = pass.getText().toString().trim();
                hotspotHostIn = host.getText().toString().trim();
                hotspotCodeIn = code.getText().toString().trim();
                joinHotspotAndSend();
            }
        });
        root.addView(join, fullWidth());
        if (Build.VERSION.SDK_INT < 29) {
            Ui.addSpacer(this, root, 10);
            root.addView(Ui.text(this, I18n.arabic
                    ? "أندرويدك أقدم من 10: انضم لشبكة المستقبِل يدويًا من إعدادات الواي فاي، ثم ارجع واضغط «انضمام وإرسال»."
                    : "Android older than 10: join the receiver network manually from Wi-Fi settings, then return and tap Join & send.",
                    14, Ui.muted(this), false));
            Button wifiSettings = Ui.button(this, I18n.arabic ? "فتح إعدادات الواي فاي" : "Open Wi-Fi settings", false);
            wifiSettings.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try { startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
                    catch (Exception ignored) {}
                }
            });
            root.addView(wifiSettings, fullWidth());
        }
    }

    private void joinHotspotAndSend() {
        final String host = hotspotHostIn.isEmpty() ? "192.168.43.1" : hotspotHostIn;
        if (Build.VERSION.SDK_INT < 29) {
            // assume user already joined manually
            startTcpSend(host, NetLayers.TCP_PORT, hotspotCodeIn, "hotspot");
            return;
        }
        toast(I18n.t("connecting"));
        NetLayers.joinHotspot(this, hotspotSsidIn, hotspotPassIn, new NetLayers.JoinCallback() {
            public void onJoined(android.net.Network network) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        startTcpSend(host, NetLayers.TCP_PORT, hotspotCodeIn, "hotspot");
                    }
                });
            }
            public void onFailed(final String detail) {
                runOnUiThread(new Runnable() {
                    public void run() {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle(I18n.t("error_title"))
                                .setMessage(I18n.t("err_hotspot") + "\n\n" + detail)
                                .setPositiveButton(I18n.t("done"), null)
                                .show();
                    }
                });
            }
        });
    }

    private String[] bluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    private void buildBluetooth(LinearLayout root) {
        root.addView(Ui.text(this, I18n.t("bt_hint"), 14, Ui.muted(this), false));
        Ui.addSpacer(this, root, 8);
        String[] perms = bluetoothPermissions();
        if (!hasPermissions(perms)) { permissionCard(root, perms); return; }
        BluetoothAdapter adapter = NetLayers.bluetoothAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            root.addView(Ui.text(this, I18n.t("err_bt"), 15, Ui.danger(), true));
            Button enable = Ui.button(this, I18n.arabic ? "تشغيل البلوتوث" : "Turn on Bluetooth", true);
            enable.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
                    } catch (Exception ignored) {}
                }
            });
            root.addView(enable, fullWidth());
            return;
        }
        Button search = Ui.button(this, "🔍 " + I18n.t("bt_search"), true);
        search.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startBluetoothDiscovery(); }
        });
        root.addView(search, fullWidth());
        Ui.addSpacer(this, root, 10);
        try {
            Set<BluetoothDevice> paired = adapter.getBondedDevices();
            if (paired != null && !paired.isEmpty()) {
                root.addView(Ui.text(this, I18n.t("bt_paired"), 16, Ui.text(this), true));
                for (final BluetoothDevice device : paired) {
                    root.addView(btRow(device));
                }
            }
        } catch (SecurityException ignored) {}
        if (!btFound.isEmpty()) {
            Ui.addSpacer(this, root, 10);
            root.addView(Ui.text(this, I18n.t("bt_search"), 16, Ui.text(this), true));
            for (final BluetoothDevice device : btFound) {
                root.addView(btRow(device));
            }
        }
    }

    private LinearLayout btRow(final BluetoothDevice device) {
        String name;
        try { name = device.getName(); } catch (Exception e) { name = null; }
        if (name == null) name = device.getAddress();
        return itemRow("🔵 " + name, device.getAddress(), false, new View.OnClickListener() {
            public void onClick(View v) {
                final EditText codeInput = input(I18n.t("pairing_code"), "", true);
                codeInput.setGravity(Gravity.CENTER);
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(I18n.t("pairing_code"))
                        .setView(codeInput)
                        .setPositiveButton(I18n.t("connect"), new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                List<Model.SendItem> items = expandSelection();
                                lastFactory = TransferManager.bluetoothFactory(device);
                                lastCode = codeInput.getText().toString().trim();
                                lastMethod = "bluetooth"; lastHost = null; lastItems = items;
                                mgr.startSend(items, lastFactory, lastCode, "bluetooth", null, 0);
                                showTransfer();
                            }
                        })
                        .setNegativeButton(I18n.t("cancel"), null)
                        .show();
            }
        });
    }

    private void startBluetoothDiscovery() {
        btFound.clear();
        if (btReceiver != null) {
            try { unregisterReceiver(btReceiver); } catch (Exception ignored) {}
        }
        btReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (BluetoothDevice.ACTION_FOUND.equals(intent.getAction())) {
                    BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (device != null && !btFound.contains(device)) {
                        btFound.add(device);
                        if (screen == SCR_DEVICE && deviceMethod.equals("bluetooth")) showDevice();
                    }
                }
            }
        };
        registerReceiver(btReceiver, new IntentFilter(BluetoothDevice.ACTION_FOUND));
        BluetoothAdapter adapter = NetLayers.bluetoothAdapter();
        try {
            if (adapter != null) adapter.startDiscovery();
        } catch (SecurityException ignored) {}
        toast(I18n.t("searching_devices"));
    }

    private void buildBrowserSend(LinearLayout root) {
        root.addView(Ui.text(this, I18n.t("browser_hint"), 15, Ui.text(this), false));
        Ui.addSpacer(this, root, 8);
        LinearLayout warn = Ui.card(this);
        warn.setBackground(Ui.round(Ui.dark(this) ? 0xFF3A321F : 0xFFFFF3D6, 20, this));
        warn.addView(Ui.text(this, "⚠ " + I18n.t("browser_warn"), 14, Ui.text(this), false));
        root.addView(warn);
        Ui.addSpacer(this, root, 10);
        Button start = Ui.button(this, "🌐 " + I18n.t("browser_send"), true);
        start.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                mgr.startBrowser(expandSelection());
                showBrowser();
            }
        });
        root.addView(start, fullWidth());
    }

    // ================= receive =================
    private void showReceive() {
        screen = SCR_RECEIVE;
        // permissions that make receiving work well; requested once here
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (Build.VERSION.SDK_INT <= 28
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
        }
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.NEARBY_WIFI_DEVICES);
        }
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_PERM);
        }
        if (!mgr.isReceiving()) mgr.startReceiving();
        else mgr.resetDirectReceiverCallback();

        LinearLayout root = page(I18n.t("receive"), true);
        String ip = NetLayers.localIp();
        LinearLayout card = Ui.card(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView ready = Ui.text(this, "● " + I18n.t("receive_ready"), 20, Ui.accent2(), true);
        ready.setGravity(Gravity.CENTER);
        card.addView(ready);
        Ui.addSpacer(this, card, 6);
        TextView hint = Ui.text(this, I18n.t("receive_hint"), 14, Ui.muted(this), false);
        hint.setGravity(Gravity.CENTER);
        card.addView(hint);
        Ui.addSpacer(this, card, 12);
        if (ip != null) {
            String payload = NetLayers.connectPayload(ip, mgr.receivePort, mgr.pairingCode,
                    Store.deviceName());
            Bitmap qr = Qr.bitmap(payload, Ui.dp(this, 240));
            if (qr != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(qr);
                iv.setBackground(Ui.round(0xFFFFFFFF, 16, this));
                iv.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        Ui.dp(this, 264), Ui.dp(this, 264));
                lp.gravity = Gravity.CENTER_HORIZONTAL;
                card.addView(iv, lp);
            }
            Ui.addSpacer(this, card, 10);
            TextView addr = Ui.text(this, I18n.t("your_address") + ": " + ip + ":" + mgr.receivePort,
                    15, Ui.text(this), false);
            addr.setGravity(Gravity.CENTER);
            card.addView(addr);
        } else {
            card.addView(Ui.text(this, I18n.t("err_no_wifi"), 15, Ui.danger(), true));
        }
        Ui.addSpacer(this, card, 8);
        TextView codeLabel = Ui.text(this, I18n.t("your_code"), 14, Ui.muted(this), false);
        codeLabel.setGravity(Gravity.CENTER);
        card.addView(codeLabel);
        TextView code = Ui.text(this, mgr.pairingCode, 40, Ui.text(this), true);
        code.setGravity(Gravity.CENTER);
        code.setLetterSpacing(0.25f);
        card.addView(code);
        TextView waiting = Ui.text(this, I18n.t("waiting_connection") + " • " + Store.deviceName(),
                14, Ui.muted(this), false);
        waiting.setGravity(Gravity.CENTER);
        card.addView(waiting);
        root.addView(card);

        // hotspot
        LinearLayout hs = Ui.card(this);
        hs.addView(Ui.text(this, "📶 " + I18n.t("hotspot_create"), 17, Ui.text(this), true));
        Ui.addSpacer(this, hs, 6);
        hs.addView(Ui.text(this, I18n.t("hotspot_hint"), 14, Ui.muted(this), false));
        Ui.addSpacer(this, hs, 10);
        if (!mgr.hotspotSsid.isEmpty()) {
            hs.addView(Ui.text(this, I18n.t("ssid") + ": " + mgr.hotspotSsid, 16, Ui.text(this), true));
            hs.addView(Ui.text(this, I18n.t("password") + ": " + mgr.hotspotPass, 16, Ui.text(this), false));
            hs.addView(Ui.text(this, I18n.t("your_address") + ": " + mgr.hotspotIp + ":" + mgr.receivePort,
                    15, Ui.text(this), false));
            Ui.addSpacer(this, hs, 10);
            String payload = NetLayers.hotspotPayload(mgr.hotspotSsid, mgr.hotspotPass,
                    mgr.hotspotIp, mgr.receivePort, mgr.pairingCode);
            Bitmap qr = Qr.bitmap(payload, Ui.dp(this, 220));
            if (qr != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(qr);
                iv.setBackground(Ui.round(0xFFFFFFFF, 16, this));
                iv.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        Ui.dp(this, 240), Ui.dp(this, 240));
                lp.gravity = Gravity.CENTER_HORIZONTAL;
                hs.addView(iv, lp);
            }
        } else {
            Button create = Ui.button(this, I18n.t("hotspot_create"), true);
            create.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    String[] perms = directPermissions();
                    if (!hasPermissions(perms)) {
                        requestPermissions(perms, REQ_PERM);
                        return;
                    }
                    mgr.hotspot.start(MainActivity.this, new NetLayers.HotspotCallback() {
                        public void onStarted(String ssid, String password, String ip) {
                            mgr.hotspotSsid = ssid; mgr.hotspotPass = password; mgr.hotspotIp = ip;
                            if (screen == SCR_RECEIVE) showReceive();
                        }
                        public void onFailed(final String detail) {
                            runOnUiThread(new Runnable() {
                                public void run() {
                                    new AlertDialog.Builder(MainActivity.this)
                                            .setTitle(I18n.t("error_title"))
                                            .setMessage(I18n.t("err_hotspot") + "\n\n" + detail)
                                            .setPositiveButton(I18n.t("done"), null)
                                            .show();
                                }
                            });
                        }
                    });
                    toast(I18n.t("connecting"));
                }
            });
            hs.addView(create, fullWidth());
        }
        root.addView(hs);

        // browser receive
        Button browser = Ui.button(this, "🌐 " + I18n.t("browser_receive"), false);
        browser.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                mgr.startBrowser(new ArrayList<Model.SendItem>());
                showBrowser();
            }
        });
        root.addView(browser, fullWidth());
        Ui.addSpacer(this, root, 10);
        Button stop = Ui.dangerButton(this, I18n.t("stop_receiving"));
        stop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                mgr.stopReceiving();
                showHome();
            }
        });
        root.addView(stop, fullWidth());
    }

    // ================= browser mode screen =================
    private void showBrowser() {
        screen = SCR_BROWSER;
        LinearLayout root = page(I18n.t("method_browser"), true);
        root.addView(Ui.text(this, I18n.t("browser_hint"), 15, Ui.text(this), false));
        Ui.addSpacer(this, root, 10);
        LinearLayout card = Ui.card(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        if (!mgr.browserUrl.isEmpty() && !mgr.browserUrl.contains("?")) {
            Bitmap qr = Qr.bitmap(mgr.browserUrl, Ui.dp(this, 240));
            if (qr != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(qr);
                iv.setBackground(Ui.round(0xFFFFFFFF, 16, this));
                iv.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        Ui.dp(this, 264), Ui.dp(this, 264));
                lp.gravity = Gravity.CENTER_HORIZONTAL;
                card.addView(iv, lp);
            }
            Ui.addSpacer(this, card, 10);
            TextView url = Ui.text(this, mgr.browserUrl, 16, Ui.accent(), true);
            url.setGravity(Gravity.CENTER);
            url.setTextIsSelectable(true);
            card.addView(url);
        } else {
            card.addView(Ui.text(this, I18n.t("err_no_wifi"), 15, Ui.danger(), true));
        }
        if (!mgr.browserNote.isEmpty()) {
            Ui.addSpacer(this, card, 8);
            TextView note = Ui.text(this, mgr.browserNote, 15, Ui.accent2(), true);
            note.setGravity(Gravity.CENTER);
            card.addView(note);
        }
        root.addView(card);
        LinearLayout warn = Ui.card(this);
        warn.setBackground(Ui.round(Ui.dark(this) ? 0xFF3A321F : 0xFFFFF3D6, 20, this));
        warn.addView(Ui.text(this, "⚠ " + I18n.t("browser_warn"), 14, Ui.text(this), false));
        root.addView(warn);
        Ui.addSpacer(this, root, 10);
        Button copy = Ui.button(this, I18n.t("copy_link"), false);
        copy.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { copyToClipboard(mgr.browserUrl); }
        });
        root.addView(copy, fullWidth());
        Ui.addSpacer(this, root, 10);
        Button stop = Ui.dangerButton(this, I18n.t("stop_browser"));
        stop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                mgr.stopBrowser();
                if (mgr.isReceiving()) showReceive(); else showHome();
            }
        });
        root.addView(stop, fullWidth());
    }

    // ================= transfer progress =================
    private void showTransfer() {
        screen = SCR_TRANSFER;
        stopDiscoveryHelpers();
        lastTransferState = mgr.state;
        synchronized (mgr.rows) { lastTransferRowCount = mgr.rows.size(); }
        transferRowDetails.clear();
        transferRowBars.clear();
        LinearLayout root = page(I18n.t("transferring"), true);
        int st = mgr.state;
        LinearLayout card = Ui.card(this);
        String title;
        if (st == TransferManager.ST_DONE_OK) title = "✓ " + I18n.t("done_ok");
        else if (st == TransferManager.ST_DONE_FAIL) title = "✕ " + I18n.t("done_fail");
        else if (st == TransferManager.ST_CONNECTING) title = I18n.t("connecting");
        else if (st == TransferManager.ST_RECONNECTING) title = I18n.t("reconnecting");
        else if (st == TransferManager.ST_WAITING_APPROVAL) title = I18n.t("waiting_approval");
        else if (st == TransferManager.ST_PAUSED) title = "⏸ " + I18n.t("paused");
        else title = I18n.t("transferring");
        card.addView(Ui.text(this, title, 20,
                st == TransferManager.ST_DONE_OK ? Ui.accent2()
                        : st == TransferManager.ST_DONE_FAIL ? Ui.danger() : Ui.text(this), true));
        Ui.addSpacer(this, card, 6);
        StringBuilder meta = new StringBuilder();
        if (!mgr.peerName.isEmpty()) meta.append(mgr.peerName).append(" • ");
        meta.append(methodLabel(mgr.method));
        meta.append(" • ").append(mgr.encrypted ? "🔒 " + I18n.t("encrypted")
                : "🔓 " + I18n.t("not_encrypted"));
        card.addView(Ui.text(this, meta.toString(), 14, Ui.muted(this), false));
        Ui.addSpacer(this, card, 12);
        ProgressBar pb = Ui.progress(this);
        transferBar = pb;
        int percent = mgr.overallTotal > 0
                ? (int) (mgr.overallDone * 1000 / mgr.overallTotal) : 0;
        pb.setProgress(Math.min(percent, 1000));
        card.addView(pb, fullWidth());
        Ui.addSpacer(this, card, 8);
        transferDetail = Ui.text(this, (percent / 10) + "% • "
                + Model.humanSize(mgr.overallDone) + " / " + Model.humanSize(mgr.overallTotal)
                + " • " + I18n.t("speed") + " " + Model.humanSize(mgr.speedBps) + "/s"
                + " • " + I18n.t("eta") + " " + Ui.etaText(mgr.etaSec),
                15, Ui.text(this), false);
        card.addView(transferDetail);
        root.addView(card);

        if (st == TransferManager.ST_DONE_FAIL && !mgr.errorKey.isEmpty()) {
            errorCard(root, mgr.errorKey, mgr.errorDetail);
        }

        // controls
        LinearLayout controls = Ui.row(this);
        if (st == TransferManager.ST_TRANSFERRING || st == TransferManager.ST_PAUSED
                || st == TransferManager.ST_CONNECTING || st == TransferManager.ST_RECONNECTING
                || st == TransferManager.ST_WAITING_APPROVAL) {
            Button pauseBtn = Ui.button(this,
                    mgr.isPaused() ? "▶ " + I18n.t("resume") : "⏸ " + I18n.t("pause"), false);
            pauseBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (mgr.isPaused()) mgr.resume(); else mgr.pause();
                    showTransfer();
                }
            });
            controls.addView(pauseBtn, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Button cancelBtn = Ui.dangerButton(this, I18n.t("cancel"));
            cancelBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { mgr.cancelTransfer(); }
            });
            controls.addView(cancelBtn, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            root.addView(controls);
        } else if (st == TransferManager.ST_DONE_OK || st == TransferManager.ST_DONE_FAIL) {
            if (st == TransferManager.ST_DONE_FAIL && mgr.sending == false && lastFactory != null
                    && lastItems != null) {
                Button retry = Ui.button(this, I18n.arabic ? "↻ إعادة المحاولة (استكمال)" : "↻ Retry (resume)", true);
                retry.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        mgr.startSend(lastItems, lastFactory, lastCode, lastMethod, lastHost, lastPort);
                        showTransfer();
                    }
                });
                controls.addView(retry, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            }
            Button historyBtn = Ui.button(this, I18n.t("history"), false);
            historyBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { mgr.resetToIdle(); showHistory(); }
            });
            controls.addView(historyBtn, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Button homeBtn = Ui.button(this, I18n.t("done"), true);
            homeBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    mgr.resetToIdle();
                    if (mgr.isReceiving()) showReceive(); else showHome();
                }
            });
            controls.addView(homeBtn, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            root.addView(controls);
        }
        Ui.addSpacer(this, root, 12);

        // file rows
        List<TransferManager.FileRow> snapshot;
        synchronized (mgr.rows) { snapshot = new ArrayList<>(mgr.rows); }
        for (final TransferManager.FileRow row : snapshot) {
            LinearLayout r = Ui.column(this);
            r.setBackground(Ui.round(Ui.surface(this), 16, this));
            r.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
            r.setLayoutParams(lp);
            String statusIcon = "ok".equals(row.status) ? "✓ "
                    : "already".equals(row.status) || "skipped".equals(row.status) ? "↷ "
                    : "fail".equals(row.status) ? "✕ " : "";
            TextView name = Ui.text(this, statusIcon + Ui.kindIcon(row.kind, row.mime) + " " + row.name,
                    16, Ui.text(this), true);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(name);
            String detail = Model.humanSize(row.done) + " / " + Model.humanSize(row.size);
            if ("already".equals(row.status)) detail += " • " + I18n.t("already_there");
            if ("skipped".equals(row.status)) detail += " • " + I18n.t("skipped_conflict");
            if (!row.path.isEmpty()) detail += "\n" + row.path;
            TextView detailView = Ui.text(this, detail, 13, Ui.muted(this), false);
            r.addView(detailView);
            transferRowDetails.add(detailView);
            ProgressBar fp = Ui.progress(this);
            if (row.size > 0) fp.setProgress((int) (row.done * 1000 / row.size));
            fp.setVisibility(row.size > 0 && row.done < row.size ? View.VISIBLE : View.GONE);
            Ui.addSpacer(this, r, 6);
            r.addView(fp, fullWidth());
            transferRowBars.add(fp);
            // actions for received files
            if (!mgr.sending && "ok".equals(row.status)) {
                Ui.addSpacer(this, r, 8);
                LinearLayout acts = Ui.row(this);
                if (row.kind == Model.KIND_APP) {
                    Button install = Ui.button(this, "⬇ " + I18n.t("install"), true);
                    install.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { installGroup(row.groupId); }
                    });
                    acts.addView(install);
                } else if (row.kind == Model.KIND_TEXT) {
                    Button copy = Ui.button(this, I18n.t("copy_text"), true);
                    copy.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { copyReceivedText(row.uri, row.path); }
                    });
                    acts.addView(copy);
                } else if (row.kind == Model.KIND_CONTACT) {
                    Button imp = Ui.button(this, I18n.t("import_contacts"), true);
                    imp.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { openFile(row.uri, row.path, "text/x-vcard"); }
                    });
                    acts.addView(imp);
                }
                Button open = Ui.button(this, I18n.t("open"), false);
                open.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { openFile(row.uri, row.path, row.mime); }
                });
                acts.addView(open);
                Button share = Ui.button(this, I18n.t("share"), false);
                share.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { shareFile(row.uri, row.path, row.mime); }
                });
                acts.addView(share);
                r.addView(acts);
            }
            root.addView(r);
        }
    }

    private void showIncomingOfferDialog() {
        final Model.Offer offer = mgr.incomingOffer;
        if (offer == null) return;
        offerDialogShowing = true;
        StringBuilder msg = new StringBuilder();
        msg.append(offer.senderName).append(" ").append(I18n.t("wants_to_send"))
                .append(" ").append(offer.files.size()).append(" ").append(I18n.t("files_count"))
                .append(" • ").append(Model.humanSize(offer.totalSize)).append("\n");
        msg.append(I18n.t("save_to")).append(": ").append(mgr.destStore().displayBasePath()).append("\n");
        msg.append(I18n.t("free_space")).append(": ")
                .append(Model.humanSize(mgr.incomingFreeSpace)).append("\n\n");
        int shown = 0;
        for (Model.OfferFile f : offer.files) {
            if (++shown > 12) { msg.append("…\n"); break; }
            msg.append(Ui.kindIcon(f.kind, f.mime)).append(" ").append(f.relPath)
                    .append(" (").append(Model.humanSize(f.size)).append(")\n");
        }
        LinearLayout content = Ui.column(this);
        content.setPadding(Ui.dp(this, 22), Ui.dp(this, 8), Ui.dp(this, 22), Ui.dp(this, 8));
        content.addView(Ui.text(this, msg.toString(), 15, Ui.text(this), false));
        final CheckBox trust = new CheckBox(this);
        trust.setText(I18n.arabic ? "تذكّر هذا الجهاز كموثوق (قبول تلقائي لاحقًا)"
                : "Remember as trusted (auto-accept later)");
        trust.setVisibility(Store.trustedEnabled() ? View.VISIBLE : View.GONE);
        content.addView(trust);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("📥 " + I18n.t("incoming"))
                .setView(content)
                .setPositiveButton(I18n.t("accept"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        offerDialogShowing = false;
                        mgr.decideOffer(true, trust.isChecked());
                        showTransfer();
                    }
                })
                .setNegativeButton(I18n.t("reject"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        offerDialogShowing = false;
                        mgr.decideOffer(false, false);
                    }
                })
                .setCancelable(false)
                .create();
        dialog.show();
        // bring app forward if needed
        if (screen != SCR_RECEIVE && screen != SCR_TRANSFER) showTransfer();
    }

    // ================= file actions =================
    private Uri uriFor(String uri, String path) {
        if (uri != null && !uri.isEmpty()) return Uri.parse(uri);
        if (path != null && !path.isEmpty()) {
            File f = new File(path);
            if (f.isFile()) return FileShareProvider.uriFor(f);
        }
        return null;
    }

    private void openFile(String uri, String path, String mime) {
        Uri u = uriFor(uri, path);
        if (u == null) { toast(I18n.t("err_generic")); return; }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(u, mime == null || mime.isEmpty() ? "*/*" : mime);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(i); }
        catch (Exception e) { toast(I18n.arabic ? "لا تطبيق يفتح هذا الملف" : "No app can open this file"); }
    }

    private void shareFile(String uri, String path, String mime) {
        Uri u = uriFor(uri, path);
        if (u == null) { toast(I18n.t("err_generic")); return; }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType(mime == null || mime.isEmpty() ? "*/*" : mime);
        i.putExtra(Intent.EXTRA_STREAM, u);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(Intent.createChooser(i, I18n.t("share"))); }
        catch (Exception e) { toast(I18n.t("err_generic")); }
    }

    private void copyReceivedText(String uri, String path) {
        Uri u = uriFor(uri, path);
        if (u == null) return;
        try {
            InputStream is = getContentResolver().openInputStream(u);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0 && bos.size() < 200000) bos.write(buf, 0, n);
            is.close();
            copyToClipboard(new String(bos.toByteArray(), "UTF-8"));
        } catch (Exception e) {
            toast(I18n.t("err_generic"));
        }
    }

    private void installGroup(String groupId) {
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            toast(I18n.t("install_hint"));
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception ignored) {}
            return;
        }
        final List<Uri> uris = new ArrayList<>();
        // from current rows first, else history
        synchronized (mgr.rows) {
            for (TransferManager.FileRow row : mgr.rows) {
                if (row.kind == Model.KIND_APP && groupId != null && groupId.equals(row.groupId)) {
                    Uri u = uriFor(row.uri, row.path);
                    if (u != null) uris.add(u);
                }
            }
        }
        if (uris.isEmpty()) {
            long latest = 0;
            for (Store.HistoryEntry e : Store.history()) {
                if ("received".equals(e.direction) && groupId != null && groupId.equals(e.groupId)) {
                    latest = Math.max(latest, e.ts);
                }
            }
            for (Store.HistoryEntry e : Store.history()) {
                if ("received".equals(e.direction) && groupId != null && groupId.equals(e.groupId)
                        && latest - e.ts < 10 * 60 * 1000) {
                    Uri u = uriFor(e.uri, e.path);
                    if (u != null) uris.add(u);
                }
            }
        }
        if (uris.isEmpty()) { toast(I18n.t("err_generic")); return; }
        toast(I18n.t("connecting"));
        Thread t = new Thread(new Runnable() {
            public void run() {
                final String error = Pickers.installApks(MainActivity.this, uris);
                if (error != null) runOnUiThread(new Runnable() {
                    public void run() { toast(I18n.t("err_generic") + " " + error); }
                });
            }
        });
        t.setDaemon(true);
        t.start();
    }

    // ================= history =================
    private void showHistory() {
        screen = SCR_HISTORY;
        LinearLayout root = page(I18n.t("history"), true);
        List<Button> chips = new ArrayList<>();
        chips.add(chip(I18n.t("received"), historyTab == 0, historyTabClick(0)));
        chips.add(chip(I18n.t("sent"), historyTab == 1, historyTabClick(1)));
        chips.add(chip(I18n.t("incomplete"), historyTab == 2, historyTabClick(2)));
        root.addView(chipRow(chips));
        Ui.addSpacer(this, root, 10);

        if (historyTab == 2) {
            buildIncomplete(root);
            return;
        }
        String direction = historyTab == 0 ? "received" : "sent";
        List<Store.HistoryEntry> entries = new ArrayList<>();
        for (Store.HistoryEntry e : Store.history()) {
            if (direction.equals(e.direction)) entries.add(e);
        }
        if (entries.isEmpty()) {
            root.addView(Ui.text(this, I18n.t("no_history"), 15, Ui.muted(this), false));
            return;
        }
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",
                java.util.Locale.US);
        for (final Store.HistoryEntry e : entries) {
            LinearLayout card = Ui.card(this);
            TextView name = Ui.text(this, Ui.kindIcon(e.kind, e.mime) + " " + e.name,
                    16, Ui.text(this), true);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            card.addView(name);
            card.addView(Ui.text(this, Model.humanSize(e.size) + " • " + e.peer + " • "
                    + methodLabel(e.method) + " • " + fmt.format(new java.util.Date(e.ts)),
                    13, Ui.muted(this), false));
            if (e.path != null && !e.path.isEmpty()) {
                card.addView(Ui.text(this, e.path, 12, Ui.muted(this), false));
            }
            Ui.addSpacer(this, card, 8);
            LinearLayout acts = Ui.row(this);
            if ("received".equals(e.direction)) {
                if (e.kind == Model.KIND_APP) {
                    Button install = Ui.button(this, I18n.t("install"), true);
                    install.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { installGroup(e.groupId); }
                    });
                    acts.addView(install);
                } else if (e.kind == Model.KIND_TEXT) {
                    Button copy = Ui.button(this, I18n.t("copy_text"), true);
                    copy.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { copyReceivedText(e.uri, e.path); }
                    });
                    acts.addView(copy);
                } else if (e.kind == Model.KIND_CONTACT) {
                    Button imp = Ui.button(this, I18n.t("import_contacts"), true);
                    imp.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) { openFile(e.uri, e.path, "text/x-vcard"); }
                    });
                    acts.addView(imp);
                }
                Button open = Ui.button(this, I18n.t("open"), false);
                open.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { openFile(e.uri, e.path, e.mime); }
                });
                acts.addView(open);
                Button share = Ui.button(this, I18n.t("share"), false);
                share.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { shareFile(e.uri, e.path, e.mime); }
                });
                acts.addView(share);
            } else {
                if (e.uri != null && !e.uri.isEmpty()) {
                    Button resend = Ui.button(this, I18n.t("resend"), true);
                    resend.setOnClickListener(new View.OnClickListener() {
                        public void onClick(View v) {
                            selectedItems.clear(); selectedApps.clear(); selectedContacts.clear();
                            selectedItems.add(Pickers.uriItem(MainActivity.this,
                                    Uri.parse(e.uri), e.name, e.kind));
                            showDevice();
                        }
                    });
                    acts.addView(resend);
                }
            }
            Button delete = Ui.dangerButton(this, I18n.t("delete"));
            delete.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    Store.deleteHistory(e.id);
                    showHistory();
                }
            });
            acts.addView(delete);
            card.addView(acts);
            root.addView(card);
        }
    }

    private View.OnClickListener historyTabClick(final int tab) {
        return new View.OnClickListener() {
            public void onClick(View v) { historyTab = tab; showHistory(); }
        };
    }

    private void buildIncomplete(LinearLayout root) {
        root.addView(Ui.text(this, I18n.t("resume_hint"), 14, Ui.muted(this), false));
        Ui.addSpacer(this, root, 10);
        if (mgr.destStore() instanceof MediaDestStore) {
            final MediaDestStore store = (MediaDestStore) mgr.destStore();
            List<MediaDestStore.PartInfo> parts = store.listParts();
            if (parts.isEmpty()) {
                root.addView(Ui.text(this, I18n.t("no_history"), 15, Ui.muted(this), false));
                return;
            }
            for (final MediaDestStore.PartInfo p : parts) {
                String[] meta = Store.partMeta(p.partKey);
                String total = meta != null && meta.length > 1
                        ? " / " + Model.humanSize(parseLong(meta[1])) : "";
                LinearLayout card = Ui.card(this);
                card.addView(Ui.text(this, "⏳ " + p.cleanName, 16, Ui.text(this), true));
                card.addView(Ui.text(this, Model.humanSize(p.size) + total + " • " + p.relPath,
                        13, Ui.muted(this), false));
                Ui.addSpacer(this, card, 8);
                Button delete = Ui.dangerButton(this, I18n.t("delete"));
                delete.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) { confirmDeletePart(store, p); }
                });
                card.addView(delete);
                root.addView(card);
            }
        } else {
            File base = new File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "ابعتها");
            List<File> parts = new ArrayList<>();
            collectParts(base, parts);
            if (parts.isEmpty()) {
                root.addView(Ui.text(this, I18n.t("no_history"), 15, Ui.muted(this), false));
                return;
            }
            for (final File part : parts) {
                LinearLayout card = Ui.card(this);
                card.addView(Ui.text(this, "⏳ " + part.getName(), 16, Ui.text(this), true));
                card.addView(Ui.text(this, Model.humanSize(part.length()) + " • " + part.getAbsolutePath(),
                        13, Ui.muted(this), false));
                Ui.addSpacer(this, card, 8);
                Button delete = Ui.dangerButton(this, I18n.t("delete"));
                delete.setOnClickListener(new View.OnClickListener() {
                    public void onClick(View v) {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle(I18n.t("delete_incomplete_q"))
                                .setPositiveButton(I18n.t("yes_delete"),
                                        new DialogInterface.OnClickListener() {
                                            public void onClick(DialogInterface d, int w) {
                                                part.delete();
                                                showHistory();
                                            }
                                        })
                                .setNegativeButton(I18n.t("cancel"), null)
                                .show();
                    }
                });
                card.addView(delete);
                root.addView(card);
            }
        }
    }

    private long parseLong(String s) {
        try { return Long.parseLong(s); } catch (Exception e) { return 0; }
    }

    private void collectParts(File dir, List<File> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) collectParts(k, out);
            else if (k.getName().endsWith(".part")) out.add(k);
        }
    }

    private void confirmDeletePart(final MediaDestStore store, final MediaDestStore.PartInfo p) {
        new AlertDialog.Builder(this)
                .setTitle(I18n.t("delete_incomplete_q"))
                .setMessage(p.cleanName)
                .setPositiveButton(I18n.t("yes_delete"), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        store.deletePart(p);
                        showHistory();
                    }
                })
                .setNegativeButton(I18n.t("cancel"), null)
                .show();
    }

    // ================= settings =================
    private void showSettings() {
        screen = SCR_SETTINGS;
        LinearLayout root = page(I18n.t("settings"), true);

        LinearLayout langCard = Ui.card(this);
        langCard.addView(Ui.text(this, I18n.t("language"), 17, Ui.text(this), true));
        Ui.addSpacer(this, langCard, 8);
        LinearLayout langRow = Ui.row(this);
        Button ar = Ui.button(this, "العربية", I18n.arabic);
        ar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { Store.setLang("ar"); mgr.refreshDestStore(); showSettings(); }
        });
        langRow.addView(ar, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button en = Ui.button(this, "English", !I18n.arabic);
        en.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { Store.setLang("en"); mgr.refreshDestStore(); showSettings(); }
        });
        langRow.addView(en, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        langCard.addView(langRow);
        root.addView(langCard);

        LinearLayout themeCard = Ui.card(this);
        themeCard.addView(Ui.text(this, I18n.t("theme"), 17, Ui.text(this), true));
        Ui.addSpacer(this, themeCard, 8);
        LinearLayout themeRow = Ui.row(this);
        String[] themeLabels = {I18n.t("theme_system"), I18n.t("theme_light"), I18n.t("theme_dark")};
        for (int i = 0; i < 3; i++) {
            final int value = i;
            Button b = Ui.button(this, themeLabels[i], Store.theme() == i);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { Store.setTheme(value); showSettings(); }
            });
            themeRow.addView(b, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        }
        themeCard.addView(themeRow);
        root.addView(themeCard);

        LinearLayout nameCard = Ui.card(this);
        nameCard.addView(Ui.text(this, I18n.t("device_name"), 17, Ui.text(this), true));
        final EditText nameInput = input(Store.deviceName(), Store.deviceName(), false);
        nameInput.setLayoutDirection(I18n.arabic ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR);
        nameCard.addView(nameInput);
        Button saveName = Ui.button(this, I18n.t("done"), true);
        saveName.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                Store.setDeviceName(nameInput.getText().toString());
                toast(I18n.t("done"));
            }
        });
        nameCard.addView(saveName, fullWidth());
        root.addView(nameCard);

        LinearLayout folderCard = Ui.card(this);
        folderCard.addView(Ui.text(this, I18n.t("receive_folder"), 17, Ui.text(this), true));
        folderCard.addView(Ui.text(this, mgr.destStore().displayBasePath(), 15, Ui.muted(this), false));
        folderCard.addView(Ui.text(this, I18n.t("free_space") + ": "
                + Model.humanSize(mgr.destStore().freeSpace()), 14, Ui.muted(this), false));
        root.addView(folderCard);

        LinearLayout conflictCard = Ui.card(this);
        conflictCard.addView(Ui.text(this, I18n.t("conflict"), 17, Ui.text(this), true));
        RadioGroup group = new RadioGroup(this);
        String[] conflictLabels = {I18n.t("conflict_keep"), I18n.t("conflict_replace"),
                I18n.t("conflict_skip")};
        for (int i = 0; i < 3; i++) {
            RadioButton rb = new RadioButton(this);
            rb.setText(conflictLabels[i]);
            rb.setTextColor(Ui.text(this));
            rb.setChecked(Store.conflictPolicy() == i);
            final int value = i;
            rb.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { Store.setConflictPolicy(value); }
            });
            group.addView(rb);
        }
        conflictCard.addView(group);
        root.addView(conflictCard);

        LinearLayout trustedCard = Ui.card(this);
        LinearLayout trustedRow = Ui.row(this);
        trustedRow.addView(Ui.text(this, I18n.t("trusted"), 17, Ui.text(this), true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch trustedSwitch = new Switch(this);
        trustedSwitch.setChecked(Store.trustedEnabled());
        trustedSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                Store.setTrustedEnabled(checked);
                showSettings();
            }
        });
        trustedRow.addView(trustedSwitch);
        trustedCard.addView(trustedRow);
        trustedCard.addView(Ui.text(this, I18n.t("trusted_hint"), 13, Ui.muted(this), false));
        for (final String[] trusted : Store.trustedList()) {
            LinearLayout row = Ui.row(this);
            row.addView(Ui.text(this, "✓ " + trusted[1], 15, Ui.text(this), false),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            Button remove = Ui.dangerButton(this, I18n.t("delete"));
            remove.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { Store.removeTrusted(trusted[0]); showSettings(); }
            });
            row.addView(remove);
            trustedCard.addView(row);
        }
        root.addView(trustedCard);

        LinearLayout encCard = Ui.card(this);
        LinearLayout encRow = Ui.row(this);
        encRow.addView(Ui.text(this, I18n.t("encryption"), 17, Ui.text(this), true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Switch encSwitch = new Switch(this);
        encSwitch.setChecked(Store.encryptionOn());
        encSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                Store.setEncryptionOn(checked);
            }
        });
        encRow.addView(encSwitch);
        encCard.addView(encRow);
        encCard.addView(Ui.text(this, I18n.t("encryption_hint"), 13, Ui.muted(this), false));
        root.addView(encCard);

        Button legal = Ui.button(this, I18n.t("legal"), false);
        legal.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(I18n.t("legal"))
                        .setMessage(legalText())
                        .setPositiveButton(I18n.t("done"), null)
                        .show();
            }
        });
        root.addView(legal, fullWidth());
        Ui.addSpacer(this, root, 10);
        LinearLayout about = Ui.card(this);
        about.addView(Ui.text(this, I18n.t("about") + " v1.1", 17, Ui.text(this), true));
        about.addView(Ui.text(this, I18n.t("about_body"), 14, Ui.muted(this), false));
        root.addView(about);
        LinearLayout devInfo = Ui.card(this);
        devInfo.addView(DeveloperInfo.build(this, I18n.arabic, Ui.text(this),
                Ui.muted(this), Ui.surface2(this), Ui.surface2(this),
                Ui.accent(), "Ibaatha"));
        root.addView(devInfo);
    }

    private String legalText() {
        try {
            InputStream is = getAssets().open("notices.txt");
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            is.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "ZXing core — Apache License 2.0. See notices.txt in source package.";
        }
    }

    @Override
    public void onBackPressed() {
        switch (screen) {
            case SCR_PICK:
            case SCR_HISTORY:
            case SCR_SETTINGS:
                showHome();
                break;
            case SCR_DEVICE:
                stopDiscoveryHelpers();
                showPick();
                break;
            case SCR_RECEIVE:
                showHome();
                break;
            case SCR_BROWSER:
                if (mgr.isReceiving()) showReceive(); else showHome();
                break;
            case SCR_TRANSFER:
                mgr.resetToIdle();
                showHome();
                break;
            default:
                super.onBackPressed();
        }
    }
}
