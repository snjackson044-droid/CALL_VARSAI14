package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.Gravity;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.num;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 4.3 Machine interface: cars and machines through adapters. Bluetooth OBD-II (ELM327), Modbus RTU over a USB
 * RS232/RS485 adapter, Modbus TCP over Wi-Fi/Ethernet, an OPC UA reachability check, and the machine's own web HMI in a
 * browser view. Read-only by default: a write (register, coil, clearing trouble codes) needs the per-machine
 * "I'm authorized to control this machine" switch AND an on-screen confirmation every single time.
 */
final class Machines {
    static final String OBD = "obd", MODBUS_TCP = "modbus_tcp", MODBUS_RTU = "modbus_rtu", OPCUA = "opcua", WEB = "web";
    private static final String[][] TYPES = {
            {OBD, "Car / truck: Bluetooth OBD-II adapter (ELM327)"},
            {MODBUS_TCP, "Modbus TCP (Wi-Fi / Ethernet: PLC, drive, meter)"},
            {MODBUS_RTU, "Modbus RTU (USB RS232 / RS485 adapter)"},
            {OPCUA, "OPC UA server (check only; opens its web HMI)"},
            {WEB, "Web HMI (the machine's own web page)"},
    };

    private final Activity a;
    private final Features.Host host;
    private final SharedPreferences prefs;
    private final java.util.Map<String, String> lastReading = new java.util.HashMap<>();
    private LinearLayout listBox;

    Machines(Activity a, Features.Host host) {
        this.a = a;
        this.host = host;
        this.prefs = host.prefs();
    }

    // ---------- Storage ----------

    JSONArray all() {
        try { return new JSONArray(prefs.getString("machines", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    private void save(JSONArray arr) { prefs.edit().putString("machines", arr.toString()).apply(); }

    JSONObject find(String name) {
        JSONArray arr = all();
        String n = name == null ? "" : name.trim();
        if (n.isEmpty() && arr.length() == 1) return arr.optJSONObject(0);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && o.optString("name").equalsIgnoreCase(n)) return o;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && o.optString("name").toLowerCase(Locale.ROOT).contains(n.toLowerCase(Locale.ROOT)) && !n.isEmpty()) return o;
        }
        return null;
    }

    private void put(JSONObject m, String oldName) {
        JSONArray arr = all(), out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !o.optString("name").equalsIgnoreCase(oldName == null ? m.optString("name") : oldName)) out.put(o);
        }
        out.put(m);
        save(out);
    }

    private void remove(String name) {
        JSONArray arr = all(), out = new JSONArray();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && !o.optString("name").equalsIgnoreCase(name)) out.put(o);
        }
        save(out);
    }

    String describeAll() {
        JSONArray arr = all();
        if (arr.length() == 0) return "No machines are set up yet. The user adds them in the Machines page (More > Machines).";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            sb.append("- ").append(o.optString("name")).append(": ").append(typeLabel(o.optString("type")))
              .append(where(o)).append(o.optBoolean("authorized") ? " (control authorized by the user)" : " (read-only)").append('\n');
        }
        return sb.toString().trim();
    }

    private static String typeLabel(String t) {
        for (String[] x : TYPES) if (x[0].equals(t)) return x[1];
        return t;
    }

    private static String where(JSONObject o) {
        switch (o.optString("type")) {
            case OBD: return ", adapter " + o.optString("bt_name", o.optString("bt_address"));
            case MODBUS_TCP: return ", " + o.optString("host") + ":" + o.optInt("port", 502) + " unit " + o.optInt("unit", 1);
            case MODBUS_RTU: return ", USB " + o.optInt("baud", 9600) + " " + o.optString("parity", "N") + " unit " + o.optInt("unit", 1);
            case OPCUA: return ", " + o.optString("host") + ":" + o.optInt("port", 4840);
            default: return ", " + o.optString("url");
        }
    }

    // ---------- Page ----------

    void page() {
        LinearLayout form = Ui.page(a, "Machines", null);
        TextView warn = Ui.note(form, "\u26A0\uFE0F Read-only by default. Only connect to machines you own or are authorized to work on. "
                + "Changing values on a running machine can move it, stop a process or damage it: writes need the per-machine "
                + "authorization switch AND your confirmation on screen every time. Follow lockout/tagout before any physical work.");
        warn.setTextColor(0xFFB3261E);
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Add machine", 0xFF2D7FF9, v -> edit(null)),
                Ui.pill(a, "USB devices", 0xFF8E8E93, v -> show("USB devices", UsbSerial.list(a)))));
        listBox = new LinearLayout(a);
        listBox.setOrientation(LinearLayout.VERTICAL);
        form.addView(listBox);
        Ui.header(form, "What works");
        Ui.note(form, "OBD-II: VIN, live data and trouble codes through a classic-Bluetooth ELM327 adapter (pair it in Android's "
                + "Bluetooth settings first; BLE-only adapters aren't supported). Modbus TCP and RTU: read coils, discrete inputs, "
                + "holding and input registers. USB adapters: FTDI, CH340, CP210x and standard CDC chips. OPC UA: the app checks "
                + "that the server answers, but it can't browse or read OPC UA tags (that needs a full OPC UA client); use the "
                + "machine's web HMI or a PC client for tags. Web HMI: the machine's own page in a browser view. Nothing here has "
                + "been tested on real machines yet.");
        refreshList();
    }

    private void refreshList() {
        if (listBox == null) return;
        listBox.removeAllViews();
        JSONArray arr = all();
        if (arr.length() == 0) { Ui.note(listBox, "\nNo machines yet. Tap Add machine."); return; }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject m = arr.optJSONObject(i);
            if (m == null) continue;
            TextView t = Ui.label(a, "\n" + m.optString("name") + (m.optBoolean("authorized") ? "  \uD83D\uDD13 control authorized" : "  \uD83D\uDD12 read-only"), 16, 0xFF111111);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            listBox.addView(t);
            Ui.note(listBox, typeLabel(m.optString("type")) + where(m));
            String type = m.optString("type");
            String name = m.optString("name");
            switch (type) {
                case OBD:
                    listBox.addView(Ui.buttonRow(a,
                            Ui.pill(a, "VIN", 0xFF2D7FF9, v -> runAsync(name, "vin")),
                            Ui.pill(a, "Live data", 0xFF2D7FF9, v -> runAsync(name, "live")),
                            Ui.pill(a, "Trouble codes", 0xFF2D7FF9, v -> runAsync(name, "codes"))));
                    listBox.addView(Ui.buttonRow(a,
                            Ui.pill(a, "Clear codes", m.optBoolean("authorized") ? 0xFFFF3B30 : 0xFFBBBBBB, v -> writeAsync(name, "clear_codes", 0, 0)),
                            Ui.pill(a, "Edit", 0xFF8E8E93, v -> edit(m))));
                    break;
                case MODBUS_TCP: case MODBUS_RTU:
                    listBox.addView(Ui.buttonRow(a,
                            Ui.pill(a, "Read", 0xFF2D7FF9, v -> readDialog(m)),
                            Ui.pill(a, "Write", m.optBoolean("authorized") ? 0xFFFF3B30 : 0xFFBBBBBB, v -> writeDialog(m)),
                            Ui.pill(a, "Edit", 0xFF8E8E93, v -> edit(m))));
                    break;
                case OPCUA:
                    listBox.addView(Ui.buttonRow(a,
                            Ui.pill(a, "Check server", 0xFF2D7FF9, v -> runAsync(name, "check")),
                            Ui.pill(a, "Web HMI", 0xFF2D7FF9, v -> openHmi(m)),
                            Ui.pill(a, "Edit", 0xFF8E8E93, v -> edit(m))));
                    break;
                default:
                    listBox.addView(Ui.buttonRow(a,
                            Ui.pill(a, "Open HMI", 0xFF2D7FF9, v -> openHmi(m)),
                            Ui.pill(a, "Edit", 0xFF8E8E93, v -> edit(m))));
            }
        }
    }

    private void edit(JSONObject old) {
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(a, 20);
        f.setPadding(p, p / 2, p, 0);
        EditText name = Ui.field(f, "Name (what you'll call it)", old == null ? "" : old.optString("name"), false);
        TextView tl = Ui.label(a, "Kind", 14, 0xFF222222);
        f.addView(tl);
        Spinner type = new Spinner(a);
        String[] labels = new String[TYPES.length];
        for (int i = 0; i < TYPES.length; i++) labels[i] = TYPES[i][1];
        type.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, labels));
        for (int i = 0; old != null && i < TYPES.length; i++) if (TYPES[i][0].equals(old.optString("type"))) type.setSelection(i);
        f.addView(type);
        EditText host = Ui.field(f, "IP address / host (Modbus TCP, OPC UA)", old == null ? "" : old.optString("host"), false);
        EditText port = Ui.field(f, "Port (Modbus 502, OPC UA 4840)", old == null ? "" : String.valueOf(old.optInt("port", 0) == 0 ? "" : old.optInt("port")), false);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText unit = Ui.field(f, "Modbus unit / slave id", old == null ? "1" : String.valueOf(old.optInt("unit", 1)), false);
        unit.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText baud = Ui.field(f, "Baud rate (Modbus RTU)", old == null ? "9600" : String.valueOf(old.optInt("baud", 9600)), false);
        baud.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText parity = Ui.field(f, "Parity N, E or O (Modbus RTU; from the device manual)", old == null ? "N" : old.optString("parity", "N"), false);
        EditText url = Ui.field(f, "Web HMI address (like http://192.168.1.50)", old == null ? "" : old.optString("url"), false);
        TextView bl = Ui.label(a, "OBD adapter (paired Bluetooth device)", 14, 0xFF222222);
        f.addView(bl);
        Spinner bt = new Spinner(a);
        List<String[]> paired = ObdLink.paired(a);
        String[] btLabels = new String[paired.size() + 1];
        btLabels[0] = paired.isEmpty() ? "(none paired, or Nearby devices not allowed)" : "(choose)";
        for (int i = 0; i < paired.size(); i++) btLabels[i + 1] = paired.get(i)[0] + "  " + paired.get(i)[1];
        bt.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, btLabels));
        for (int i = 0; old != null && i < paired.size(); i++) if (paired.get(i)[1].equals(old.optString("bt_address"))) bt.setSelection(i + 1);
        f.addView(bt);
        android.widget.Switch auth = new android.widget.Switch(a);
        auth.setText("I'm authorized to control this machine (allows writes, each confirmed on screen)");
        auth.setChecked(old != null && old.optBoolean("authorized"));
        auth.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 8));
        auth.setOnCheckedChangeListener((sw, on) -> {
            if (!on) return;
            new AlertDialog.Builder(a).setTitle("Allow control?")
                    .setMessage("Turn this on only if you own this machine or are authorized to operate it, and you know what each "
                            + "register or coil does. Writing values can start, stop or move equipment. Every write still asks you first.")
                    .setPositiveButton("I'm authorized", null)
                    .setNegativeButton("Cancel", (d, w) -> sw.setChecked(false))
                    .setCancelable(false).show();
        });
        f.addView(auth);
        if (paired.isEmpty() && !BluetoothAudio.allowed(a))
            PermissionCenter.ensure(a, new String[]{"android.permission.BLUETOOTH_CONNECT"}, () -> { }, null);
        ScrollView sv = new ScrollView(a);
        sv.addView(f);
        AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle(old == null ? "Add machine" : "Edit machine").setView(sv)
                .setPositiveButton("Save", (d, w) -> {
                    try {
                        String n = name.getText().toString().trim();
                        if (n.isEmpty()) n = "Machine " + (all().length() + 1);
                        String t = TYPES[type.getSelectedItemPosition()][0];
                        JSONObject m = new JSONObject().put("name", n).put("type", t)
                                .put("host", host.getText().toString().trim())
                                .put("port", parse(port.getText().toString(), OPCUA.equals(t) ? 4840 : 502))
                                .put("unit", parse(unit.getText().toString(), 1))
                                .put("baud", parse(baud.getText().toString(), 9600))
                                .put("parity", parity.getText().toString().trim().toUpperCase(Locale.ROOT).startsWith("E") ? "E"
                                        : parity.getText().toString().trim().toUpperCase(Locale.ROOT).startsWith("O") ? "O" : "N")
                                .put("url", url.getText().toString().trim())
                                .put("authorized", auth.isChecked());
                        int bi = bt.getSelectedItemPosition();
                        if (bi > 0) m.put("bt_address", paired.get(bi - 1)[1]).put("bt_name", paired.get(bi - 1)[0]);
                        else if (old != null) m.put("bt_address", old.optString("bt_address")).put("bt_name", old.optString("bt_name"));
                        put(m, old == null ? null : old.optString("name"));
                        refreshList();
                    } catch (Exception ignored) {
                    }
                })
                .setNegativeButton("Cancel", null);
        if (old != null) b.setNeutralButton("Delete", (d, w) -> new AlertDialog.Builder(a).setMessage("Delete " + old.optString("name") + "?")
                .setPositiveButton("Delete", (x, y) -> { remove(old.optString("name")); refreshList(); })
                .setNegativeButton("Keep", null).show());
        b.show();
    }

    private static int parse(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private void readDialog(JSONObject m) {
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(a, 20);
        f.setPadding(p, p / 2, p, 0);
        Spinner what = new Spinner(a);
        String[] kinds = {"holding registers", "input registers", "coils", "discrete inputs"};
        what.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, kinds));
        f.addView(what);
        EditText addr = Ui.field(f, "Start address (0-based, or 40001 style)", "0", false);
        addr.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText count = Ui.field(f, "How many (1-60)", "10", false);
        count.setInputType(InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(a).setTitle("Read " + m.optString("name")).setView(f)
                .setPositiveButton("Read", (d, w) -> new Thread(() -> {
                    String r = read(m.optString("name"), kinds[what.getSelectedItemPosition()], parse(addr.getText().toString(), 0),
                            parse(count.getText().toString(), 10));
                    show(m.optString("name"), r);
                }).start())
                .setNegativeButton("Cancel", null).show();
    }

    private void writeDialog(JSONObject m) {
        if (!m.optBoolean("authorized")) { show(m.optString("name"), notAuthorized(m)); return; }
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(a, 20);
        f.setPadding(p, p / 2, p, 0);
        Spinner what = new Spinner(a);
        String[] kinds = {"holding register", "coil"};
        what.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, kinds));
        f.addView(what);
        EditText addr = Ui.field(f, "Address (0-based, or 40001 style for registers)", "", false);
        addr.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText val = Ui.field(f, "Value (register 0-65535; coil 1 = ON, 0 = off)", "", false);
        val.setInputType(InputType.TYPE_CLASS_NUMBER);
        new AlertDialog.Builder(a).setTitle("Write to " + m.optString("name")).setView(f)
                .setPositiveButton("Next", (d, w) -> writeAsync(m.optString("name"), kinds[what.getSelectedItemPosition()],
                        parse(addr.getText().toString(), -1), parse(val.getText().toString(), -1)))
                .setNegativeButton("Cancel", null).show();
    }

    private void runAsync(String name, String what) {
        host.status("Talking to " + name + "...");
        new Thread(() -> {
            JSONObject m = find(name);
            String r;
            if (m == null) r = "No machine called " + name;
            else if (OBD.equals(m.optString("type"))) r = obd(m, what);
            else if ("check".equals(what)) r = check(m);
            else r = read(name, what, 0, 10);
            host.status("");
            show(name, r);
        }, "machine").start();
    }

    private void writeAsync(String name, String what, int addr, int value) {
        new Thread(() -> show(name, write(name, what, addr, value)), "machine-write").start();
    }

    private void show(String title, String text) {
        a.runOnUiThread(() -> {
            if (a.isFinishing()) return;
            TextView t = new TextView(a);
            t.setText(text);
            t.setTextIsSelectable(true);
            t.setTypeface(Typeface.MONOSPACE);
            t.setTextSize(13);
            int p = Ui.dp(a, 20);
            t.setPadding(p, p / 2, p, 0);
            ScrollView sv = new ScrollView(a);
            sv.addView(t);
            new AlertDialog.Builder(a).setTitle(title).setView(sv).setPositiveButton("OK", null)
                    .setNeutralButton("Ask him about it", (d, w) -> host.askAbout(new java.util.ArrayList<>(),
                            "Explain these readings from my machine \"" + title + "\" in plain words, and flag anything that looks wrong:\n" + text))
                    .show();
        });
    }

    // ---------- Operations (background thread) ----------

    private String obd(JSONObject m, String what) {
        if (!BluetoothAudio.allowed(a)) {
            PermissionCenter.ensure(a, new String[]{"android.permission.BLUETOOTH_CONNECT"}, () -> { }, null);
            return "Android needs the Nearby devices (Bluetooth) permission. Tap Allow, then try again.";
        }
        String addr = m.optString("bt_address");
        if (addr.isEmpty()) return "Choose the paired OBD adapter in Edit first.";
        try (ObdLink l = ObdLink.open(a, addr)) {
            String r;
            switch (what) {
                case "vin": r = "VIN: " + l.vin(); break;
                case "codes": r = l.codes(); break;
                case "clear_codes": r = l.clearCodes(); break;
                default: r = l.live();
            }
            lastReading.put(m.optString("name"), r);
            return r;
        } catch (Exception e) {
            return "Couldn't read the car: " + e.getMessage();
        }
    }

    private String check(JSONObject m) {
        try {
            String r = OPCUA.equals(m.optString("type")) ? Modbus.opcUaHello(m.optString("host"), m.optInt("port", 4840))
                    : "Nothing to check for this kind of machine.";
            lastReading.put(m.optString("name"), r);
            return r + (OPCUA.equals(m.optString("type")) ? " Reading OPC UA tags isn't supported in this app; use its web HMI or a PC OPC UA client." : "");
        } catch (Exception e) {
            return "No OPC UA answer from " + m.optString("host") + ":" + m.optInt("port", 4840) + " (" + e.getMessage() + "). Check the IP, port and that the phone is on the machine's network.";
        }
    }

    /** Reads values (Modbus) or data (OBD: what = vin, live or codes). Blocking. */
    String read(String name, String what, int address, int count) {
        JSONObject m = find(name);
        if (m == null) return "No machine called '" + name + "'. Known machines:\n" + describeAll();
        String type = m.optString("type");
        if (OBD.equals(type)) return obd(m, what == null || what.isEmpty() ? "live" : what.toLowerCase(Locale.ROOT).contains("vin") ? "vin"
                : what.toLowerCase(Locale.ROOT).contains("code") ? "codes" : "live");
        if (OPCUA.equals(type)) return check(m);
        if (WEB.equals(type)) return "That machine only has a web HMI; open it to see its values.";
        int fn = Modbus.function(what);
        int start = Modbus.address(fn, Math.max(0, address));
        int n = Math.max(1, Math.min(fn <= 2 ? 200 : 60, count <= 0 ? 10 : count));
        try {
            byte[] pdu = Modbus.readPdu(fn, start, n);
            byte[] r;
            if (MODBUS_TCP.equals(type)) {
                if (m.optString("host").isEmpty()) return "Set the machine's IP address in Edit first.";
                r = Modbus.tcp(m.optString("host"), m.optInt("port", 502), m.optInt("unit", 1), pdu);
            } else {
                int baud = m.optInt("baud", 9600);
                String par = m.optString("parity", "N");
                try (UsbSerial port = UsbSerial.open(a, baud, par.charAt(0), "N".equals(par) ? 2 : 1)) {
                    r = Modbus.rtu(port, m.optInt("unit", 1), pdu, baud);
                }
            }
            String out = Modbus.describe(r, fn, start, n);
            lastReading.put(name, out);
            return out;
        } catch (Exception e) {
            return "Couldn't read " + name + ": " + e.getMessage();
        }
    }

    private String notAuthorized(JSONObject m) {
        return "Writes are off for " + m.optString("name") + ". It's read-only until the owner turns on \"I'm authorized to control "
                + "this machine\" in Machines > Edit.";
    }

    /** Writes one value (or clears OBD codes). Always needs the authorization switch and an on-screen yes. Blocking. */
    String write(String name, String what, int address, int value) {
        JSONObject m = find(name);
        if (m == null) return "No machine called '" + name + "'.";
        if (!m.optBoolean("authorized")) return notAuthorized(m);
        String type = m.optString("type");
        String w = what == null ? "" : what.toLowerCase(Locale.ROOT);
        if (OBD.equals(type)) {
            if (!w.contains("clear")) return "For cars, the only change allowed is clearing trouble codes.";
            boolean ok = Approvals.ask(a, "Clear trouble codes on " + name + "?",
                    "This erases stored codes and freeze-frame data and turns off the check-engine light. The problem isn't fixed by "
                    + "clearing; if it's still there, the light comes back. Emissions readiness resets until you drive a while.\n\n"
                    + "Engine off, key ON is safest.", "Clear codes");
            if (!ok) return "The user didn't confirm, so nothing was cleared.";
            return obd(m, "clear_codes");
        }
        if (!(MODBUS_TCP.equals(type) || MODBUS_RTU.equals(type))) return "Writing isn't supported for this kind of machine.";
        boolean coil = w.startsWith("coil");
        if (address < 0 || value < 0 || (!coil && value > 65535)) return "Give an address and a value (0-65535; coils 1 or 0).";
        int fn = coil ? Modbus.WRITE_COIL : Modbus.WRITE_REGISTER;
        int addr = coil ? address : Modbus.address(Modbus.HOLDING, address);
        String desc = (coil ? "Coil " + addr + " \u2192 " + (value != 0 ? "ON" : "off") : "Holding register " + addr + " (" + (40001 + addr) + ") \u2192 " + value)
                + "\nMachine: " + name + where(m);
        boolean ok = Approvals.ask(a, "Change a value on " + name + "?",
                desc + "\n\nThis can change how the machine runs right now. Make sure the area is clear and you know what this "
                + (coil ? "coil" : "register") + " controls.", "Write it");
        if (!ok) return "The user didn't confirm, so nothing was written.";
        try {
            byte[] pdu = Modbus.writePdu(fn, addr, value);
            byte[] r;
            if (MODBUS_TCP.equals(type)) r = Modbus.tcp(m.optString("host"), m.optInt("port", 502), m.optInt("unit", 1), pdu);
            else {
                int baud = m.optInt("baud", 9600);
                String par = m.optString("parity", "N");
                try (UsbSerial port = UsbSerial.open(a, baud, par.charAt(0), "N".equals(par) ? 2 : 1)) {
                    r = Modbus.rtu(port, m.optInt("unit", 1), pdu, baud);
                }
            }
            if ((r[0] & 0x80) != 0) return "The machine refused the write: " + Modbus.exception(r[1] & 0xFF);
            return "Done: " + desc.split("\n")[0] + ". The machine confirmed it.";
        } catch (Exception e) {
            return "The write failed: " + e.getMessage();
        }
    }

    // ---------- Web HMI ----------

    void openHmi(JSONObject m) {
        String u = m.optString("url", "").trim();
        if (u.isEmpty() && !m.optString("host").isEmpty()) u = "http://" + m.optString("host");
        if (u.isEmpty()) { show(m.optString("name"), "Set the web HMI address in Edit first."); return; }
        if (!u.startsWith("http")) u = "http://" + u;
        final String url = u;
        a.runOnUiThread(() -> {
            Dialog d = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
            LinearLayout page = new LinearLayout(a);
            page.setOrientation(LinearLayout.VERTICAL);
            LinearLayout bar = new LinearLayout(a);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10), Ui.dp(a, 8));
            bar.setBackgroundColor(Color.WHITE);
            android.webkit.WebView web = new android.webkit.WebView(a);
            bar.addView(Ui.pill(a, "Close", 0xFF8E8E93, v -> d.dismiss()));
            TextView t = Ui.label(a, "  " + m.optString("name") + " \u2013 " + url, 14, 0xFF111111);
            t.setSingleLine(true);
            bar.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            bar.addView(Ui.pill(a, "Reload", 0xFF2D7FF9, v -> web.reload()));
            page.addView(bar);
            web.getSettings().setJavaScriptEnabled(true);
            web.getSettings().setDomStorageEnabled(true);
            web.getSettings().setBuiltInZoomControls(true);
            web.getSettings().setDisplayZoomControls(false);
            web.getSettings().setUseWideViewPort(true);
            web.getSettings().setLoadWithOverviewMode(true);
            web.setWebViewClient(new android.webkit.WebViewClient() {
                @Override
                public android.webkit.WebResourceResponse shouldInterceptRequest(android.webkit.WebView view, android.webkit.WebResourceRequest r) {
                    // 4.4.3: cleartext is off app-wide; the machine's own http:// page on the local network loads through Net.
                    return Net.intercept(r);
                }
                @Override
                public void onReceivedSslError(android.webkit.WebView view, android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                    // Machines often use self-signed certificates. Ask the user every time; never accept silently.
                    new AlertDialog.Builder(a).setTitle("Certificate not trusted")
                            .setMessage("The machine's page at " + error.getUrl() + " uses a certificate Android doesn't trust (common on "
                                    + "machines with self-signed certificates). Continue only if this is your machine on your own network.")
                            .setPositiveButton("Continue", (x, y) -> handler.proceed())
                            .setNegativeButton("Go back", (x, y) -> handler.cancel())
                            .setCancelable(false).show();
                }
            });
            page.addView(web, new LinearLayout.LayoutParams(-1, 0, 1f));
            d.setContentView(Ui.safe(page));
            Ui.lightBars(d.getWindow());
            d.setOnDismissListener(x -> web.destroy());
            d.show();
            web.loadUrl(url);
        });
    }

    // ---------- AI tool ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("machine", "Read values from the user's machines and cars through adapters (Bluetooth OBD-II, Modbus TCP, Modbus RTU over "
                        + "USB RS232/RS485, OPC UA check, web HMI) and explain them. Actions: list, read, write, check, open_hmi, open (the "
                        + "Machines page). Read-only by default. write (Modbus register/coil, or OBD clear_codes) only works when the user "
                        + "turned on authorization for that machine, and they confirm on screen every time; say exactly what you'll change "
                        + "and get a yes first, then call with confirmed=true.",
                props("action", str("list, read, write, check, open_hmi or open"), "machine", str("Machine name from list"),
                        "what", str("OBD: vin, live or codes (write: clear_codes). Modbus: holding, input, coils or discrete (write: holding register or coil)"),
                        "address", num("Modbus start address (0-based or 40001 style)"), "count", num("How many to read, 1-60"),
                        "value", num("Value to write (register 0-65535; coil 1 or 0)"), "confirmed", bool("True only after the user said yes")),
                "action"));
    }

    String run(String name, JSONObject args) {
        if (!"machine".equals(name)) return null;
        String act = args.optString("action", "list").toLowerCase(Locale.ROOT);
        String mn = args.optString("machine", "");
        switch (act) {
            case "open": a.runOnUiThread(this::page); return "Opened the Machines page.";
            case "read": {
                String r = read(mn, args.optString("what", ""), args.optInt("address", 0), args.optInt("count", 10));
                return "Readings (explain them plainly; say what's normal and what looks off; don't guess what an unlabeled register means):\n" + r;
            }
            case "check": {
                JSONObject m = find(mn);
                return m == null ? "No machine called '" + mn + "'." : check(m);
            }
            case "write": {
                if (!args.optBoolean("confirmed", false)) return "Not written. Tell the user exactly what you'd change, get a yes, then call again with confirmed=true. They'll also confirm on screen.";
                return write(mn, args.optString("what", ""), args.has("address") ? args.optInt("address", -1) : -1,
                        args.has("value") ? args.optInt("value", -1) : -1);
            }
            case "open_hmi": {
                JSONObject m = find(mn);
                if (m == null) return "No machine called '" + mn + "'.";
                openHmi(m);
                return "Opened " + m.optString("name") + "'s web HMI on screen.";
            }
            default: return describeAll();
        }
    }

    String promptNote() {
        return " Machine interface (machine tool): read cars (OBD-II) and machines (Modbus TCP/RTU, OPC UA check, web HMI); read-only "
                + "unless the user authorized a machine, and every write is confirmed on screen.";
    }
}
