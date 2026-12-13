package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.InputType;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 4.0 Autonomous e-commerce store agent: the screens (store hub, products, orders, messages, research, marketing, finances,
 * inventory and suppliers, connections, approvals, report, action log, settings, Open my store), its voice guidance and the
 * AI tools that let him run the store from a conversation.
 */
final class StoreHub {
    static final int REQ_IMAGE = 7401;
    static final int BLUE = 0xFF2D7FF9, GREEN = 0xFF34C759, GRAY = 0xFF8E8E93, RED = 0xFFFF3B30, ORANGE = 0xFFFF9500;

    private final Activity a;
    private final Features.Host host;
    private final SharedPreferences prefs;
    final AppLinks links;
    private final ExecutorService bg = Executors.newSingleThreadExecutor();
    private SpokenGuide guide;
    private Dialog hubDialog;
    private java.util.function.Consumer<String> imageSink;

    StoreHub(Activity a, Features.Host host, AppConnector apps) {
        this.a = a;
        this.host = host;
        this.prefs = host.prefs();
        this.links = new AppLinks(a, apps);
    }

    private void work(Runnable r) { bg.execute(() -> { try { r.run(); } catch (Exception e) { toast("Error: " + e.getMessage()); } }); }
    private void ui(Runnable r) { a.runOnUiThread(r); }
    private void toast(String s) { ui(() -> android.widget.Toast.makeText(a, s, android.widget.Toast.LENGTH_LONG).show()); }
    private StoreConnector store() { return StoreAgent.active(a); }

    private void info(String title, String text) {
        ui(() -> {
            TextView t = new TextView(a);
            t.setText(text);
            t.setTextIsSelectable(true);
            t.setTextSize(14);
            int p = Ui.dp(a, 20);
            t.setPadding(p, p / 2, p, 0);
            android.widget.ScrollView sv = new android.widget.ScrollView(a);
            sv.addView(t);
            new AlertDialog.Builder(a).setTitle(title).setView(sv).setPositiveButton("OK", null)
                    .setNeutralButton("Read aloud", (d, w) -> SpokenGuide.say(a, text)).show();
        });
    }

    private TextView bannerView(LinearLayout form, StoreConnector s) {
        TextView b = Ui.label(a, StoreAgent.banner(s), 14, s.practice() ? 0xFF8A5A00 : 0xFF1E7A35);
        b.setBackgroundColor(s.practice() ? 0xFFFFF4D6 : 0xFFE3F7E8);
        int p = Ui.dp(a, 10);
        b.setPadding(p, p, p, p);
        form.addView(b);
        return b;
    }

    private TextView item(LinearLayout form, String text, Runnable onTap) {
        TextView t = Ui.label(a, text, 15, 0xFF111111);
        int p = Ui.dp(a, 9);
        t.setPadding(0, p, 0, p);
        if (onTap != null) t.setOnClickListener(v -> onTap.run());
        form.addView(t);
        return t;
    }

    private TextView loading(LinearLayout form) { return Ui.note(form, "Loading\u2026"); }

    // ===================================================================== Hub

    void page() {
        if (!prefs.getBoolean("store_seen", false)) {
            // First visit: turn on the daily cycle at 9:00 AM on the Practice store (the owner can change or turn it off in Settings).
            prefs.edit().putBoolean("store_seen", true).apply();
            StoreCycle.setTime(a, true, StoreCycle.hour(a), StoreCycle.minute(a));
            if (android.os.Build.VERSION.SDK_INT >= 33)
                PermissionCenter.ensure(a, new String[]{"android.permission.POST_NOTIFICATIONS"}, () -> { }, null);
        }
        if (hubDialog != null) hubDialog.dismiss();
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "My store agent", d);
        hubDialog = d[0];
        StoreConnector s = store();
        bannerView(form, s);
        int pending = StorePolicy.pendingCount(a);
        Ui.note(form, "Daily check " + (StoreCycle.on(a) ? "at " + StoreCycle.when(a) : "is off") + " \u00B7 " + pending + " approval(s) waiting");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "\uD83C\uDF99 Guide me", BLUE, v -> guideMe()),
                Ui.pill(a, "Run daily check now", GREEN, v -> runCycle(false))));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Today's report", BLUE, v -> reportPage()),
                Ui.pill(a, "Approvals (" + pending + ")", pending > 0 ? ORANGE : GRAY, v -> approvalsPage())));
        Ui.header(form, "Run the store");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Products", BLUE, v -> productsPage()), Ui.pill(a, "Orders", BLUE, v -> ordersPage())));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Customer messages", BLUE, v -> messagesPage()), Ui.pill(a, "Inventory & suppliers", BLUE, v -> inventoryPage())));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Product research", BLUE, v -> researchPage()), Ui.pill(a, "Marketing", BLUE, v -> marketingPage())));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Finances", BLUE, v -> financePage()), Ui.pill(a, "Action log", GRAY, v -> logPage())));
        Ui.header(form, "Set up");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "\uD83D\uDE80 Open my store", GREEN, v -> openMyStore()), Ui.pill(a, "Store connections", BLUE, v -> connectionsPage())));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "App links", BLUE, v -> links.page()), Ui.pill(a, "Agent settings", GRAY, v -> settingsPage())));
        if (s.practice()) {
            Ui.header(form, "Practice");
            Ui.note(form, "Try the agent on pretend activity. Nothing here is real.");
            PracticeStore ps = new PracticeStore(a);
            form.addView(Ui.buttonRow(a, Ui.pill(a, "Pretend new order", GRAY, v -> toast(ps.simulateOrder())),
                    Ui.pill(a, "Pretend message", GRAY, v -> pretendMessage(ps))));
            form.addView(Ui.buttonRow(a, Ui.pill(a, "Reset practice store", RED, v -> new AlertDialog.Builder(a).setTitle("Reset the practice store?")
                    .setMessage("Puts the sample products, orders and messages back. Your own planned products stay.")
                    .setPositiveButton("Reset", (x, y) -> work(() -> { StoreDb.get(a).resetPractice(); toast("Practice store reset."); })).setNegativeButton("Cancel", null).show())));
        }
        Ui.header(form, "What the agent does on its own");
        Ui.note(form, "On its own: updates descriptions, organizes categories, answers routine questions, makes marketing, analyzes sales and "
                + "prepares inventory recommendations. Always asks you first (approval queue + notification + voice): spending money, buying "
                + "inventory, refunds, price changes over " + (int) StorePolicy.threshold(a) + "%, supplier agreements, accessing or moving funds and "
                + "legally binding commitments. Nothing is reported done unless the store confirmed it; see the Action log.");
        if (pending > 0 && prefs.getBoolean("store_voice_prompts", true))
            SpokenGuide.say(a, pending == 1 ? "One approval is waiting for you." : pending + " approvals are waiting for you.");
    }

    private void pretendMessage(PracticeStore ps) {
        String[][] samples = {{"Riley Jones", "Where's my package?", "Hi, where is my order? It's been a few days."},
                {"Sam Carter", "Broken on arrival", "My power bank arrived damaged and won't charge. I want a refund."},
                {"Jordan Kim", "Compatible?", "Does the car mount work with a Samsung Galaxy S24?"}};
        String[] m = samples[(int) (Math.random() * samples.length)];
        toast(ps.simulateMessage(m[0], m[1], m[2]));
    }

    /** Opens a page by name (notifications, voice, AI tool). */
    void open(String page) {
        String p = page == null ? "" : page.toLowerCase(Locale.ROOT);
        if (p.contains("approv")) approvalsPage();
        else if (p.contains("report")) reportPage();
        else if (p.contains("product") && !p.contains("research")) productsPage();
        else if (p.contains("order")) ordersPage();
        else if (p.contains("message") || p.contains("customer")) messagesPage();
        else if (p.contains("research") || p.contains("margin")) researchPage();
        else if (p.contains("market") || p.contains("ad")) marketingPage();
        else if (p.contains("financ") || p.contains("money") || p.contains("expense")) financePage();
        else if (p.contains("invent") || p.contains("supplier") || p.contains("stock")) inventoryPage();
        else if (p.contains("connect") || p.contains("key")) connectionsPage();
        else if (p.contains("open my store") || p.contains("walkthrough")) openMyStore();
        else if (p.contains("link") || p.contains("apps")) links.page();
        else if (p.contains("log")) logPage();
        else if (p.contains("setting")) settingsPage();
        else page();
    }

    // ===================================================================== Daily cycle and report

    void runCycle(boolean spoken) {
        List<SpokenGuide.Step> steps = new ArrayList<>();
        if (spoken) {
            guideClose();
            guide = new SpokenGuide(a, "Daily check", steps, this::storeCommands);
        }
        ProgressHolder ph = new ProgressHolder();
        ui(() -> ph.dlg = new AlertDialog.Builder(a).setTitle("Daily check" + (store().practice() ? " (practice)" : "")).setMessage("Starting\u2026")
                .setPositiveButton("Hide", null).show());
        work(() -> {
            StringBuilder sb = new StringBuilder();
            StoreCycle.Report r = StoreCycle.run(a, (i, name, result) -> {
                sb.append(i + 1).append(". ").append(name).append(": ").append(Ui.clip(result, 600)).append("\n\n");
                steps.add(new SpokenGuide.Step(name, Ui.clip(result, 700)));
                ui(() -> { if (ph.dlg != null) ph.dlg.setMessage(sb.toString()); });
            });
            ui(() -> {
                if (ph.dlg != null) ph.dlg.dismiss();
                if (spoken && guide != null) guide.start();
                else reportText(r.text);
            });
        });
    }

    private static final class ProgressHolder { AlertDialog dlg; }

    void reportPage() {
        String t = StoreCycle.latest(a);
        if (t == null) {
            new AlertDialog.Builder(a).setTitle("No report yet").setMessage("The first report comes after the daily check runs (" + StoreCycle.when(a) + "). Run it now?")
                    .setPositiveButton("Run now", (d, w) -> runCycle(false)).setNegativeButton("Later", null).show();
            return;
        }
        reportText(t);
    }

    private void reportText(String t) {
        TextView v = new TextView(a);
        v.setText(t);
        v.setTextIsSelectable(true);
        int p = Ui.dp(a, 18);
        v.setPadding(p, p / 2, p, 0);
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(v);
        new AlertDialog.Builder(a).setTitle("Owner report").setView(sv)
                .setPositiveButton("Share as text", (d, w) -> a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Store report").putExtra(Intent.EXTRA_TEXT, t), "Share report")))
                .setNeutralButton("Read aloud", (d, w) -> SpokenGuide.say(a, spokenReport(t)))
                .setNegativeButton("Close", null).show();
    }

    /** The report's summary lines (not the long details) for reading aloud. */
    static String spokenReport(String t) {
        if (t == null) return "There's no report yet. Say run the daily check.";
        int cut = t.indexOf("\nDetails");
        return (cut > 0 ? t.substring(0, cut) : t).replace("\uD83E\uDDEA", "").replace("$", " dollars ").replace("\u00B7", ",");
    }

    // ===================================================================== Approvals

    void approvalsPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Approvals", d);
        Ui.note(form, "Nothing in this list happens until you approve it. Money moves, supplier deals and legal commitments are recorded here; "
                + "the app can't pay or sign for you, so you finish those yourself.");
        List<StorePolicy.Approval> all = StorePolicy.list(a, false, 60);
        int pending = 0;
        for (StorePolicy.Approval x : all) if ("pending".equals(x.status)) pending++;
        if (pending > 0) form.addView(Ui.buttonRow(a, Ui.pill(a, "\uD83C\uDF99 Review by voice", BLUE, v -> { d[0].dismiss(); voiceApprovals(); })));
        if (all.isEmpty()) Ui.note(form, "No approvals yet.");
        for (StorePolicy.Approval x : all) {
            TextView t = item(form, StorePolicy.describe(x), null);
            t.setTextSize(14);
            if ("pending".equals(x.status)) {
                form.addView(Ui.buttonRow(a, Ui.pill(a, "Approve", GREEN, v -> decide(x, true, d[0])), Ui.pill(a, "Deny", RED, v -> decide(x, false, d[0]))));
            }
        }
    }

    private void decide(StorePolicy.Approval x, boolean yes, Dialog page) {
        new AlertDialog.Builder(a).setTitle((yes ? "Approve" : "Deny") + " #" + x.id + "?").setMessage(x.title + "\n\n" + x.details)
                .setPositiveButton(yes ? "Approve" : "Deny", (d, w) -> work(() -> {
                    String r = yes ? StorePolicy.approve(a, x.id) : StorePolicy.deny(a, x.id);
                    info("Result", r);
                    ui(() -> { if (page != null) page.dismiss(); approvalsPage(); });
                })).setNegativeButton("Cancel", null).show();
    }

    void voiceApprovals() {
        List<StorePolicy.Approval> list = StorePolicy.list(a, true, 30);
        List<SpokenGuide.Step> steps = new ArrayList<>();
        for (StorePolicy.Approval x : list) steps.add(new SpokenGuide.Step("Approval #" + x.id, StorePolicy.spoken(x)));
        if (steps.isEmpty()) { SpokenGuide.say(a, "No approvals are waiting."); return; }
        guideClose();
        guide = new SpokenGuide(a, "Approvals", steps, (heard, g) -> {
            StorePolicy.Approval x = list.get(Math.min(g.index(), list.size() - 1));
            if (heard.matches(".*\\b(approve|approved|yes do it|accept)\\b.*")) {
                work(() -> { String r = StorePolicy.approve(a, x.id); ui(() -> g.speakOnly(r + " Say next for the next one.")); });
                return "Approving number " + x.id + ".";
            }
            if (heard.matches(".*\\b(deny|denied|reject|no)\\b.*")) {
                work(() -> { String r = StorePolicy.deny(a, x.id); ui(() -> g.speakOnly(r + " Say next for the next one.")); });
                return "Denying number " + x.id + ".";
            }
            return storeCommands(heard, g);
        });
        guide.start();
    }

    // ===================================================================== Products

    void productsPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Products", d);
        StoreConnector s = store();
        bannerView(form, s);
        LinearLayout btns = Ui.buttonRow(a, Ui.pill(a, "Find weak listings", BLUE, v -> findWeak()));
        if (s.practice()) btns.addView(Ui.pill(a, "+ My product", GREEN, v -> editProduct(null, d[0])));
        form.addView(btns);
        if (s.practice()) Ui.note(form, "Add the products you plan to sell. They're marked planned until you move them to a real store.");
        TextView l = loading(form);
        work(() -> {
            StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 31);
            ui(() -> {
                l.setText(n.products.size() + " products" + (n.errors.isEmpty() ? "" : "\n" + String.join("\n", n.errors)));
                for (StoreModels.Product p : n.products)
                    item(form, ("planned".equals(p.status) ? "\uD83D\uDCDD " : "") + p.line() + "  \u00B7 sold " + n.sold(p) + "/30d", () -> productMenu(s, p, d[0]));
            });
        });
    }

    private void findWeak() {
        work(() -> {
            StoreConnector s = store();
            StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 31);
            List<StoreAgent.Finding> f = StoreAgent.listingProblems(n);
            StringBuilder sb = new StringBuilder();
            for (StoreAgent.Finding x : f) sb.append("\u2022 ").append(x.product.title).append(": ").append(x.problem).append("\n");
            info("Outdated or underperforming", f.isEmpty() ? "Every listing looks fine." : sb + "\nOpen a product and tap Improve description to fix the text automatically.");
        });
    }

    private void productMenu(StoreConnector s, StoreModels.Product p, Dialog page) {
        List<String> items = new ArrayList<>();
        items.add("Details and what " + s.name() + " can change");
        items.add("Improve description (agent)");
        items.add("Change category");
        items.add("Change price");
        items.add("Set stock level");
        items.add("Set my unit cost");
        items.add("Margin check");
        items.add("Draft listing");
        items.add("Make an ad");
        if (s.practice()) { items.add("Edit"); items.add("Add photo from gallery"); items.add("Delete"); }
        new AlertDialog.Builder(a).setTitle(p.title).setItems(items.toArray(new String[0]), (dd, w) -> {
            String it = items.get(w);
            if (it.startsWith("Details")) {
                StringBuilder sb = new StringBuilder();
                sb.append(p.line()).append("\nSKU ").append(p.sku).append(p.cost > 0 ? "\nYour cost " + StoreModels.money(p.cost) : "")
                        .append("\n\n").append(p.description.isEmpty() ? "(no description)" : p.description).append("\n\nPhotos: ").append(p.images.size()).append("\n\n");
                for (Map.Entry<String, String> e : StoreAgent.capsText(s).entrySet()) sb.append(e.getKey()).append(": ").append(e.getValue()).append("\n");
                info(p.title, sb.toString());
            } else if (it.startsWith("Improve")) work(() -> {
                String desc = StoreAgent.improveDescription(a, p);
                ui(() -> confirmText("New description", desc, txt -> work(() -> {
                    StoreModels.ProductChange ch = new StoreModels.ProductChange();
                    ch.description = txt;
                    info("Description", StoreAgent.agentChange(a, s, p, ch, "agent", "Owner asked to improve it"));
                })));
            });
            else if (it.startsWith("Change category")) ask("Category for " + p.title, p.category, false, v -> work(() -> {
                StoreModels.ProductChange ch = new StoreModels.ProductChange();
                ch.category = v;
                info("Category", StoreAgent.agentChange(a, s, p, ch, "agent", null));
            }));
            else if (it.startsWith("Change price")) ask("New price for " + p.title + " (now " + StoreModels.money(p.price) + ")", "", true, v -> work(() -> {
                double np = Double.parseDouble(v);
                StoreModels.ProductChange ch = new StoreModels.ProductChange();
                ch.price = np;
                // The owner is choosing this price; big changes still go through approval so a slip of the finger is caught.
                info("Price", StoreAgent.agentChange(a, s, p, ch, "owner", "Owner entered the new price"));
            }));
            else if (it.startsWith("Set stock")) ask("Units in stock for " + p.title, p.stock < 0 ? "" : String.valueOf(p.stock), true, v -> work(() -> {
                StoreModels.ProductChange ch = new StoreModels.ProductChange();
                ch.stock = (int) Double.parseDouble(v);
                info("Stock", StorePolicy.attempt(a, s, "owner", "set stock", p.title, () -> s.updateProduct(p, ch)));
            }));
            else if (it.startsWith("Set my unit cost")) ask("What one unit costs you (product + inbound shipping)", p.cost > 0 ? String.valueOf(p.cost) : "", true, v -> work(() -> {
                double c = Double.parseDouble(v);
                if (s.practice()) { p.cost = c; new PracticeStore(a).saveProduct(p, "planned".equals(p.status)); }
                else StoreAgent.setCost(a, s.id(), p, c);
                toast("Saved your cost for " + p.title + ".");
            }));
            else if (it.startsWith("Margin")) info("Margin for " + p.title, StoreAgent.margin(p.price, p.cost, 0,
                    StoreAgent.platformFee(s.practice() ? "shopify" : s.id())[0], StoreAgent.platformFee(s.practice() ? "shopify" : s.id())[1], 0));
            else if (it.startsWith("Draft listing")) work(() -> {
                String desc = StoreAgent.improveDescription(a, p);
                String body = "Title: " + p.title + "\nCategory: " + p.category + "\nPrice: " + StoreModels.money(p.price) + "\n\n" + desc;
                StoreAgent.saveDraft(a, s.id(), "listing", p.id, "Listing: " + p.title, body, p.images);
                info("Listing draft saved", body + "\n\n(Ready to publish. It goes live only through Move my practice products or when you publish it.)");
            });
            else if (it.startsWith("Make an ad")) makeAd(p, "Video script for CapCut");
            else if (it.equals("Edit")) editProduct(p, page);
            else if (it.startsWith("Add photo")) pickImage(path -> work(() -> {
                p.images.add(path);
                new PracticeStore(a).saveProduct(p, "planned".equals(p.status));
                toast("Photo added to " + p.title + ".");
            }));
            else if (it.equals("Delete")) new AlertDialog.Builder(a).setTitle("Delete " + p.title + "?").setPositiveButton("Delete", (x, y) -> {
                new PracticeStore(a).deleteProduct(p.id);
                if (page != null) page.dismiss();
                productsPage();
            }).setNegativeButton("Cancel", null).show();
        }).show();
    }

    private void editProduct(StoreModels.Product existing, Dialog page) {
        StoreModels.Product p = existing == null ? new StoreModels.Product() : existing;
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(a, 18);
        f.setPadding(pad, 0, pad, 0);
        EditText title = Ui.field(f, "Name", p.title, false);
        EditText cat = Ui.field(f, "Category", p.category, false);
        EditText price = Ui.field(f, "Selling price", p.price > 0 ? String.valueOf(p.price) : "", false);
        EditText cost = Ui.field(f, "Your cost per unit", p.cost > 0 ? String.valueOf(p.cost) : "", false);
        EditText stock = Ui.field(f, "Planned stock", p.stock >= 0 ? String.valueOf(p.stock) : "", false);
        EditText desc = Ui.field(f, "Description", p.description, false);
        desc.setSingleLine(false);
        desc.setMinLines(3);
        for (EditText e : new EditText[]{price, cost, stock}) e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(f);
        new AlertDialog.Builder(a).setTitle(existing == null ? "My planned product" : "Edit product").setView(sv)
                .setPositiveButton("Save", (d, w) -> {
                    p.title = title.getText().toString().trim();
                    if (p.title.isEmpty()) { toast("Give it a name."); return; }
                    p.category = cat.getText().toString().trim();
                    p.description = desc.getText().toString().trim();
                    p.price = parse(price.getText().toString());
                    p.cost = parse(cost.getText().toString());
                    p.stock = stock.getText().toString().trim().isEmpty() ? 0 : (int) parse(stock.getText().toString());
                    new PracticeStore(a).saveProduct(p, existing == null || "planned".equals(p.status));
                    StorePolicy.log(a, StorePlatforms.PRACTICE, "owner", existing == null ? "added planned product" : "edited product", p.title, true, "Saved on this phone");
                    if (page != null) page.dismiss();
                    productsPage();
                }).setNegativeButton("Cancel", null).show();
    }

    static double parse(String s) {
        try { return Double.parseDouble(s.replace("$", "").replace(",", "").trim()); } catch (Exception e) { return 0; }
    }

    void pickImage(java.util.function.Consumer<String> sink) {
        imageSink = sink;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
        a.startActivityForResult(Intent.createChooser(i, "Product photo"), REQ_IMAGE);
    }

    /** Copies a picked picture into the workspace (store/images) so it can be shared later. */
    boolean onResult(int request, int result, Intent data) {
        if (request != REQ_IMAGE) return false;
        java.util.function.Consumer<String> sink = imageSink;
        imageSink = null;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null || sink == null) return true;
        Uri u = data.getData();
        work(() -> {
            File dir = new File(host.tools().workspace(), "store/images");
            dir.mkdirs();
            File f = new File(dir, "img-" + System.currentTimeMillis() + ".jpg");
            try (InputStream in = a.getContentResolver().openInputStream(u); OutputStream o = new java.io.FileOutputStream(f)) {
                byte[] b = new byte[16384]; int n;
                while ((n = in.read(b)) > 0) o.write(b, 0, n);
            } catch (Exception e) { toast("Couldn't read that picture."); return; }
            sink.accept(f.getAbsolutePath());
        });
        return true;
    }

    // ===================================================================== Orders

    void ordersPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Orders", d);
        StoreConnector s = store();
        bannerView(form, s);
        TextView l = loading(form);
        work(() -> {
            StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 45);
            List<String> flags = StoreAgent.orderFlags(a, n);
            ui(() -> {
                l.setText(n.orders.size() + " orders in 45 days" + (n.errors.isEmpty() ? "" : "\n" + String.join("\n", n.errors)));
                if (!flags.isEmpty()) {
                    Ui.header(form, "Flagged");
                    for (String f : flags) Ui.note(form, "\u26A0\uFE0F " + f);
                }
                Ui.header(form, "All orders");
                for (StoreModels.Order o : n.orders) item(form, o.line(), () -> orderMenu(s, o));
            });
        });
    }

    private void orderMenu(StoreConnector s, StoreModels.Order o) {
        String[] items = {"Details", "Add tracking / mark shipped", "Refund (needs your approval)"};
        new AlertDialog.Builder(a).setTitle("Order " + o.number).setItems(items, (dd, w) -> {
            if (w == 0) work(() -> {
                StoreModels.Order full;
                try { full = s.orderDetail(o.id); } catch (Exception e) { full = o; }
                StringBuilder sb = new StringBuilder(full.line()).append("\nPayment: ").append(full.payment).append(" (").append(full.paymentRaw).append(")\n")
                        .append(new java.util.Date(full.created)).append("\n\n");
                for (StoreModels.LineItem it : full.items) sb.append(it.qty).append(" \u00D7 ").append(it.title).append("  ").append(StoreModels.money(it.price)).append("\n");
                if (!StoreModels.PAID.equals(full.payment)) sb.append("\nNot paid: don't ship this yet.");
                info("Order " + full.number, sb.toString());
            });
            else if (w == 1) {
                LinearLayout f = new LinearLayout(a);
                f.setOrientation(LinearLayout.VERTICAL);
                f.setPadding(Ui.dp(a, 18), 0, Ui.dp(a, 18), 0);
                EditText carrier = Ui.field(f, "Carrier (USPS, UPS, FedEx...)", "USPS", false);
                EditText num = Ui.field(f, "Tracking number", "", false);
                new AlertDialog.Builder(a).setTitle("Ship order " + o.number).setView(f).setPositiveButton("Save", (x, y) -> work(() -> {
                    if (!StoreModels.PAID.equals(o.payment)) { info("Not shipped", "Order " + o.number + " isn't paid (" + o.payment + "). Ship only paid orders."); return; }
                    info("Tracking", StorePolicy.attempt(a, s, "owner", "add tracking", "order " + o.number,
                            () -> s.addTracking(o, carrier.getText().toString().trim(), num.getText().toString().trim())));
                })).setNegativeButton("Cancel", null).show();
            } else ask("Refund amount for order " + o.number + " (total " + StoreModels.money(o.total) + ")", String.valueOf(o.total), true, v -> work(() -> {
                try {
                    double amt = Math.min(o.total, parse(v));
                    long id = StorePolicy.queue(a, s.id(), StorePolicy.K_REFUND, "Refund " + StoreModels.money(amt) + " on order " + o.number,
                            "Customer: " + o.customer + "\nOrder total " + StoreModels.money(o.total) + ", payment " + o.payment
                                    + (s.caps().get(StoreModels.Cap.REFUND).startsWith("no") ? "\n" + s.name() + " can't refund through its API, so approving records it and you refund in " + s.name() + "." : ""),
                            new JSONObject().put("order_id", o.id).put("amount", amt).put("reason", "Refund approved by owner")
                                    .put("how", "issue the refund in " + s.name()));
                    toast("Refund #" + id + " is in your approval queue.");
                } catch (Exception e) { toast(e.getMessage()); }
            }));
        }).show();
    }

    // ===================================================================== Customer messages

    void messagesPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Customer messages", d);
        StoreConnector s = store();
        bannerView(form, s);
        Ui.note(form, "Routine questions (order status, shipping, product questions, thanks) can be answered automatically. Refunds, complaints, "
                + "damage, disputes, legal words, discounts and anything unclear go to you.");
        TextView l = loading(form);
        work(() -> {
            List<StoreModels.Message> ms;
            String note = "";
            try { ms = s.listMessages(50); } catch (Exception e) { ms = new ArrayList<>(); note = e.getMessage(); }
            List<StoreModels.Message> fin = ms;
            String fnote = note;
            ui(() -> {
                l.setText(fnote.isEmpty() ? fin.size() + " messages" : fnote);
                for (StoreModels.Message m : fin) {
                    String kind = StoreAgent.classify(m);
                    item(form, (m.answered ? "\u2705 " : kind.startsWith("sensitive") ? "\u26A0\uFE0F " : "\uD83D\uDCAC ") + m.from + ": " + m.subject
                            + "\n" + Ui.clip(m.body, 140) + "\n(" + kind + ")", () -> messageMenu(s, m, kind));
                }
            });
        });
    }

    private void messageMenu(StoreConnector s, StoreModels.Message m, String kind) {
        work(() -> {
            String draft = StoreAgent.draftReply(a, s, m, kind);
            ui(() -> confirmText((kind.startsWith("sensitive") ? "\u26A0\uFE0F Sensitive: " : "Reply to ") + m.from, draft, txt -> work(() ->
                    info("Reply", StorePolicy.attempt(a, s, "owner", "reply to customer", m.from, () -> s.reply(m, txt))))));
        });
    }

    // ===================================================================== Research

    void researchPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Product research", d);
        StoreConnector s = store();
        bannerView(form, s);
        Ui.header(form, "Research a product idea");
        Ui.note(form, "Uses your AI service from Settings. With an OpenAI key it searches the web live; other services answer from what the model knows, and say so.");
        EditText q = Ui.field(form, "Product or niche", "", false);
        TextView out = Ui.note(form, "");
        out.setTextIsSelectable(true);
        out.setTextColor(0xFF222222);
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Research", BLUE, v -> {
            String query = q.getText().toString().trim();
            if (query.isEmpty()) return;
            out.setText("Researching\u2026");
            work(() -> {
                String r;
                try { r = StoreAgent.research(a, "Research this product idea for a small online store: " + query); } catch (Exception e) { r = e.getMessage(); }
                String fr = r;
                ui(() -> out.setText(fr));
                StoreAgent.saveDraft(a, s.id(), "research", "", "Research: " + query, fr, null);
            });
        })));
        Ui.header(form, "Margin calculator");
        EditText price = Ui.field(form, "Selling price", "", false), cost = Ui.field(form, "Your cost per unit", "", false),
                ship = Ui.field(form, "Shipping you pay per order", "0", false), ads = Ui.field(form, "Ad cost per sale", "0", false);
        Spinner plat = new Spinner(a);
        List<String> pids = new ArrayList<>(StorePlatforms.ALL.keySet());
        List<String> names = new ArrayList<>();
        for (String id : pids) names.add(StorePlatforms.get(id).name + (id.equals(StorePlatforms.PRACTICE) ? " (no fees)" : ""));
        plat.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, names));
        form.addView(plat);
        TextView m = Ui.note(form, "");
        m.setTextColor(0xFF222222);
        EditText title = Ui.field(form, "Product name (to save as a planned product)", "", false);
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Calculate", BLUE, v -> {
            double[] fee = StoreAgent.platformFee(pids.get(plat.getSelectedItemPosition()));
            m.setText(StoreAgent.margin(parse(price.getText().toString()), parse(cost.getText().toString()), parse(ship.getText().toString()), fee[0], fee[1], parse(ads.getText().toString())));
        }), Ui.pill(a, "Save as planned", GREEN, v -> {
            StoreModels.Product p = new StoreModels.Product();
            p.title = title.getText().toString().trim();
            if (p.title.isEmpty()) { toast("Name the product first."); return; }
            p.price = parse(price.getText().toString());
            p.cost = parse(cost.getText().toString());
            p.stock = 0;
            new PracticeStore(a).saveProduct(p, true);
            toast("Saved " + p.title + " to your planned products.");
        })));
        Ui.header(form, "Compare suppliers");
        EditText sp = Ui.field(form, "Product name", "", false);
        TextView so = Ui.note(form, "");
        so.setTextColor(0xFF222222);
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Compare", BLUE, v -> so.setText(StoreAgent.compareSuppliers(a, sp.getText().toString().trim())))));
    }

    // ===================================================================== Marketing

    void marketingPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Marketing", d);
        StoreConnector s = store();
        bannerView(form, s);
        Ui.note(form, "The agent writes ads, video scripts, emails and social posts and saves them as drafts. It never spends ad money; "
                + "running paid ads needs your approval and you launch them in the ad platform.");
        String[] kinds = {"Ad copy", "Video script for CapCut", "Email campaign", "Social posts"};
        for (String k : kinds) form.addView(Ui.buttonRow(a, Ui.pill(a, k, BLUE, v -> chooseProduct(p -> makeAd(p, k)))));
        Ui.header(form, "Send to an app");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Send latest ad to my Ads app", GREEN, v -> work(() -> toast(links.shareLatestAd(null)))),
                Ui.pill(a, "App links", GRAY, x -> links.page())));
        Ui.header(form, "Discount ideas");
        TextView l = loading(form);
        work(() -> {
            StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 31);
            List<String> ideas = StoreAgent.discountIdeas(n);
            ui(() -> l.setText("\u2022 " + String.join("\n\u2022 ", ideas) + "\n\nDiscounts are suggestions; the agent doesn't create discount codes."));
        });
        Ui.header(form, "Saved drafts");
        android.database.Cursor q = StoreDb.get(a).getReadableDatabase().rawQuery("SELECT title, body, kind FROM drafts ORDER BY id DESC LIMIT 25", null);
        while (q.moveToNext()) {
            String t = q.getString(0), b = q.getString(1);
            item(form, "[" + q.getString(2) + "] " + t, () -> info(t, b));
        }
        q.close();
    }

    private void chooseProduct(java.util.function.Consumer<StoreModels.Product> then) {
        work(() -> {
            List<StoreModels.Product> ps;
            try { ps = store().listProducts(100); } catch (Exception e) { toast(e.getMessage()); return; }
            String[] names = new String[ps.size()];
            for (int i = 0; i < names.length; i++) names[i] = ps.get(i).title;
            List<StoreModels.Product> fin = ps;
            ui(() -> new AlertDialog.Builder(a).setTitle("Which product?").setItems(names, (d, w) -> then.accept(fin.get(w))).show());
        });
    }

    void makeAd(StoreModels.Product p, String kind) {
        toast("Writing " + kind.toLowerCase(Locale.ROOT) + "\u2026");
        work(() -> {
            String text = StoreAgent.marketing(a, kind, p);
            String k = kind.contains("CapCut") ? "ad script" : kind.contains("Email") ? "email" : kind.contains("Social") ? "social" : "ad";
            StoreAgent.saveDraft(a, store().id(), k, p == null ? "" : p.id, kind + ": " + (p == null ? "store" : p.title), text, p == null ? null : p.images);
            StorePolicy.log(a, store().id(), "agent", "made " + kind, p == null ? "" : p.title, true, "Saved as a draft");
            ui(() -> new AlertDialog.Builder(a).setTitle(kind).setMessage(text)
                    .setPositiveButton("Send to app", (d, w) -> work(() -> toast(links.shareLatestAd(null))))
                    .setNeutralButton("Share\u2026", (d, w) -> a.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share")))
                    .setNegativeButton("Close", null).show());
        });
    }

    // ===================================================================== Finances

    void financePage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Finances", d);
        StoreConnector s = store();
        bannerView(form, s);
        form.addView(Ui.buttonRow(a, Ui.pill(a, "+ Expense", GREEN, v -> addExpense(s, d[0]))));
        TextView l = loading(form);
        work(() -> {
            StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 45);
            long now = System.currentTimeMillis() + 1;
            String t = StoreAgent.money(a, n, StoreAgent.startOfDay(0), now).text("Today") + "\n\n"
                    + StoreAgent.money(a, n, StoreAgent.startOfDay(6), now).text("This week (7 days)") + "\n\n"
                    + StoreAgent.money(a, n, StoreAgent.startOfDay(29), now).text("This month (30 days)");
            List<String> u = StoreAgent.unusual(a, n);
            ui(() -> {
                l.setText(t + "\n\nUnusual activity: " + (u.isEmpty() ? "none" : "\n\u2022 " + String.join("\n\u2022 ", u))
                        + "\n\nProfit is an estimate: product costs come from the costs you enter, platform fees are typical rates.");
                l.setTextColor(0xFF222222);
                l.setTextIsSelectable(true);
            });
        });
        Ui.header(form, "Recent expenses");
        android.database.Cursor q = StoreDb.get(a).getReadableDatabase().rawQuery("SELECT day, category, amount, note FROM expenses WHERE store=? OR store='all' ORDER BY day DESC LIMIT 30",
                new String[]{s.id()});
        java.text.DateFormat df = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT);
        while (q.moveToNext()) Ui.note(form, df.format(new java.util.Date(q.getLong(0))) + "  " + q.getString(1) + "  " + StoreModels.money(q.getDouble(2)) + "  " + q.getString(3));
        q.close();
    }

    private void addExpense(StoreConnector s, Dialog page) {
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(Ui.dp(a, 18), 0, Ui.dp(a, 18), 0);
        EditText cat = Ui.field(f, "What for (ads, packaging, plan, shipping labels...)", "", false);
        EditText amt = Ui.field(f, "Amount", "", false);
        EditText note = Ui.field(f, "Note", "", false);
        new AlertDialog.Builder(a).setTitle("Add an expense").setView(f).setPositiveButton("Save", (d, w) -> {
            StoreAgent.addExpense(a, s.id(), cat.getText().toString().trim(), parse(amt.getText().toString()), note.getText().toString().trim());
            if (page != null) page.dismiss();
            financePage();
        }).setNegativeButton("Cancel", null).show();
    }

    // ===================================================================== Inventory and suppliers

    void inventoryPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Inventory & suppliers", d);
        StoreConnector s = store();
        bannerView(form, s);
        TextView l = loading(form);
        work(() -> {
            StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 31);
            List<StoreAgent.Restock> rs = StoreAgent.restock(a, n);
            ui(() -> {
                l.setText(StoreAgent.inventoryStatus(n));
                Ui.header(form, "Reorder suggestions");
                if (rs.isEmpty()) Ui.note(form, "Nothing to reorder right now.");
                for (StoreAgent.Restock r : rs) {
                    Ui.note(form, r.text()).setTextColor(0xFF222222);
                    form.addView(Ui.buttonRow(a, Ui.pill(a, "Reorder (asks your approval)", ORANGE, v -> work(() -> {
                        try { toast("Purchase #" + StoreAgent.requestRestock(a, s, r) + " is in your approval queue."); } catch (Exception e) { toast(e.getMessage()); }
                    }))));
                }
                suppliersSection(form, d[0]);
            });
        });
    }

    private void suppliersSection(LinearLayout form, Dialog page) {
        Ui.header(form, "Suppliers");
        Ui.note(form, "Your suppliers and their prices. The agent compares landed cost (unit + shipping) and lead time. Agreements with suppliers always need your approval.");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "+ Supplier", GREEN, v -> addSupplier(page)), Ui.pill(a, "+ Price", BLUE, v -> addSupplierPrice(page))));
        android.database.Cursor q = StoreDb.get(a).getReadableDatabase().rawQuery("SELECT id,name,contact,lead_days,min_order,notes FROM suppliers ORDER BY practice, name", null);
        while (q.moveToNext()) Ui.note(form, q.getString(1) + "\n" + q.getString(2) + " \u00B7 about " + q.getInt(3) + " days \u00B7 min order " + StoreModels.money(q.getDouble(4)) + "\n" + q.getString(5));
        q.close();
    }

    private void addSupplier(Dialog page) {
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(Ui.dp(a, 18), 0, Ui.dp(a, 18), 0);
        EditText name = Ui.field(f, "Supplier name", "", false), contact = Ui.field(f, "Contact (email, site, phone)", "", false),
                lead = Ui.field(f, "Lead time in days", "7", false), min = Ui.field(f, "Minimum order ($)", "0", false), notes = Ui.field(f, "Notes", "", false);
        new AlertDialog.Builder(a).setTitle("Add a supplier").setView(f).setPositiveButton("Save", (d, w) -> {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put("name", name.getText().toString().trim()); v.put("contact", contact.getText().toString().trim());
            v.put("lead_days", (int) parse(lead.getText().toString())); v.put("min_order", parse(min.getText().toString())); v.put("notes", notes.getText().toString().trim());
            StoreDb.get(a).getWritableDatabase().insert("suppliers", null, v);
            if (page != null) page.dismiss();
            inventoryPage();
        }).setNegativeButton("Cancel", null).show();
    }

    private void addSupplierPrice(Dialog page) {
        android.database.Cursor q = StoreDb.get(a).getReadableDatabase().rawQuery("SELECT id,name FROM suppliers ORDER BY name", null);
        List<Long> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (q.moveToNext()) { ids.add(q.getLong(0)); names.add(q.getString(1)); }
        q.close();
        if (ids.isEmpty()) { toast("Add a supplier first."); return; }
        LinearLayout f = new LinearLayout(a);
        f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(Ui.dp(a, 18), 0, Ui.dp(a, 18), 0);
        Spinner sup = new Spinner(a);
        sup.setAdapter(new ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, names));
        f.addView(sup);
        EditText prod = Ui.field(f, "Product name (as in your store)", "", false), unit = Ui.field(f, "Unit cost", "", false),
                ship = Ui.field(f, "Shipping per unit", "0", false), minq = Ui.field(f, "Minimum quantity", "1", false);
        new AlertDialog.Builder(a).setTitle("Supplier price").setView(f).setPositiveButton("Save", (d, w) -> {
            android.content.ContentValues v = new android.content.ContentValues();
            v.put("supplier_id", ids.get(sup.getSelectedItemPosition())); v.put("product", prod.getText().toString().trim());
            v.put("unit_cost", parse(unit.getText().toString())); v.put("ship_per_unit", parse(ship.getText().toString()));
            v.put("min_qty", (int) parse(minq.getText().toString())); v.put("updated", System.currentTimeMillis());
            StoreDb.get(a).getWritableDatabase().insert("supplier_prices", null, v);
            toast("Saved.");
        }).setNegativeButton("Cancel", null).show();
    }

    // ===================================================================== Connections

    void connectionsPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Store connections", d);
        Ui.note(form, "Keys are stored encrypted on this phone (Android Keystore) and are never included in backups. The Practice store needs no keys.");
        String active = StoreAgent.activeId(a);
        for (StorePlatforms.Platform p : StorePlatforms.ALL.values()) {
            boolean ok = StorePlatforms.configured(a, p.id);
            item(form, (p.id.equals(active) ? "\u25B6 " : ok ? "\u2705 " : "\u2B1C ") + p.name + (p.id.equals(active) ? "  (active)" : ok ? "  (keys saved)" : ""),
                    () -> { d[0].dismiss(); platformPage(p); });
        }
    }

    void platformPage(StorePlatforms.Platform p) {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, p.name, d);
        Ui.note(form, p.help);
        if (!p.fees.isEmpty()) Ui.note(form, "Typical fees: " + p.fees + ".");
        List<EditText> fields = new ArrayList<>();
        for (StorePlatforms.Field f : p.fields) fields.add(Ui.field(form, f.label + (f.optional ? " (optional)" : ""), StorePlatforms.cred(a, p.id, f.key), f.secret));
        TextView status = Ui.note(form, "");
        status.setTextColor(0xFF222222);
        Runnable save = () -> { for (int i = 0; i < p.fields.length; i++) StorePlatforms.save(a, p.id, p.fields[i].key, fields.get(i).getText().toString()); };
        if (p.fields.length > 0) form.addView(Ui.buttonRow(a, Ui.pill(a, "Save", GREEN, v -> { save.run(); status.setText("Saved (encrypted)."); }),
                Ui.pill(a, "Test connection", BLUE, v -> {
                    save.run();
                    status.setText("Testing\u2026");
                    work(() -> {
                        String r;
                        try { r = "\u2705 " + StorePlatforms.create(a, p.id).test(); } catch (Exception e) { r = "\u274C " + e.getMessage(); }
                        String fr = r;
                        ui(() -> status.setText(fr));
                        StorePolicy.log(a, p.id, "owner", "test connection", p.name, fr.startsWith("\u2705"), fr);
                    });
                })));
        else form.addView(Ui.buttonRow(a, Ui.pill(a, "Test", BLUE, v -> work(() -> { String r = new PracticeStore(a).test(); ui(() -> status.setText(r)); }))));
        LinearLayout row = Ui.buttonRow(a, Ui.pill(a, "Make this my active store", ORANGE, v -> {
            save.run();
            if (!StorePlatforms.configured(a, p.id)) { status.setText("Fill in the required keys first."); return; }
            StoreAgent.setActive(a, p.id);
            StoreCycle.schedule(a);
            status.setText(p.name + " is now the store the agent runs." + (p.id.equals(StorePlatforms.PRACTICE) ? "" : " Real customers and money from here on."));
        }));
        if (!p.keysUrl.isEmpty()) row.addView(Ui.pill(a, "Where to get keys", GRAY, v -> web(p.keysUrl)));
        form.addView(row);
        if (!p.signUp.isEmpty()) form.addView(Ui.buttonRow(a, Ui.pill(a, "Sign up for " + p.name.split(" ")[0], GRAY, v -> web(p.signUp)),
                Ui.pill(a, "\uD83C\uDF99 Read this to me", BLUE, v -> SpokenGuide.say(a, p.help))));
        Ui.header(form, "What the agent can do on " + p.name);
        StoreConnector c = StorePlatforms.create(a, p.id);
        for (Map.Entry<String, String> e : StoreAgent.capsText(c).entrySet())
            Ui.note(form, (e.getValue().startsWith("yes") ? "\u2705 " : e.getValue().startsWith("limited") ? "\u26A0\uFE0F " : "\u274C ") + e.getKey() + ": " + e.getValue());
        if (p.fields.length > 0) form.addView(Ui.buttonRow(a, Ui.pill(a, "Forget these keys", RED, v -> {
            StorePlatforms.forget(a, p.id);
            if (StoreAgent.activeId(a).equals(p.id)) StoreAgent.setActive(a, StorePlatforms.PRACTICE);
            d[0].dismiss();
            connectionsPage();
        })));
    }

    private void web(String url) {
        try { a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception e) { toast(url); }
    }

    // ===================================================================== Open my store

    private String chosen;

    void openMyStore() {
        List<String> realIds = new ArrayList<>(StorePlatforms.ALL.keySet());
        realIds.remove(StorePlatforms.PRACTICE);
        List<SpokenGuide.Step> steps = new ArrayList<>();
        steps.add(new SpokenGuide.Step("Practice first", "Your practice store already works like a real one. Add the products you plan to sell, run research and margins, "
                + "and draft listings and ads there. When you're ready, I'll help you open a real store and move your products over."));
        steps.add(new SpokenGuide.Step("Choose a platform", "Pick where to sell. Shopify is your own branded store. Etsy suits handmade and vintage. eBay and Amazon "
                + "bring big marketplaces of buyers. WooCommerce runs on your own WordPress site. Square, BigCommerce, Wix and Walmart are options too. "
                + "Say the name, like Shopify, or tap Choose.", "Choose", () -> new AlertDialog.Builder(a).setTitle("Which platform?")
                .setItems(names(realIds), (d, w) -> { chosen = realIds.get(w); if (guide != null) guide.speakOnly(StorePlatforms.get(chosen).name + " it is. Say next step."); }).show()));
        steps.add(new SpokenGuide.Step("Sign up", "Create your seller account on the platform's website. Say do it and I'll open the sign up page for the platform you chose.",
                "Open sign up", () -> { StorePlatforms.Platform p = StorePlatforms.get(pick()); web(p.signUp); }));
        steps.add(new SpokenGuide.Step("Get your keys", "Next, the keys that let me work your store. Say do it and I'll explain where they are for your platform and open that page. "
                + "You can also ask, how do I get my Shopify key.", "Explain and open", () -> {
            StorePlatforms.Platform p = StorePlatforms.get(pick());
            if (guide != null) guide.speakOnly(p.help);
            web(p.keysUrl);
        }));
        steps.add(new SpokenGuide.Step("Enter the keys", "Paste the keys into the connection page. They're stored encrypted on this phone. Say do it to open it.",
                "Open connection page", () -> platformPage(StorePlatforms.get(pick()))));
        steps.add(new SpokenGuide.Step("Test the connection", "Now I'll check the keys work. Say do it.", "Test", () -> work(() -> {
            String r;
            try { r = "It works. " + StorePlatforms.create(a, pick()).test(); } catch (Exception e) { r = "That didn't work: " + e.getMessage(); }
            String fr = r;
            ui(() -> { if (guide != null) guide.speakOnly(fr); });
        })));
        steps.add(new SpokenGuide.Step("Move my practice products", "I can copy your practice and planned products to the new store. Nothing is published until you "
                + "approve it in the approval queue. Say do it to pick products.", "Pick products", this::movePractice));
        steps.add(new SpokenGuide.Step("Approve", "Open the approval queue and approve the move when you're happy with it. Say do it to open approvals.", "Open approvals", this::approvalsPage));
        steps.add(new SpokenGuide.Step("Go live", "Last, make the new store the one I run every day. From then on it's real customers and real money, and I'll still ask you "
                + "before refunds, big price changes or spending.", "Make it active", () -> {
            String id = pick();
            if (!StorePlatforms.configured(a, id)) { if (guide != null) guide.speakOnly("The keys for " + StorePlatforms.get(id).name + " aren't saved yet."); return; }
            StoreAgent.setActive(a, id);
            StoreCycle.schedule(a);
            if (guide != null) guide.speakOnly(StorePlatforms.get(id).name + " is now your active store.");
        }));
        guideClose();
        guide = new SpokenGuide(a, "Open my store", steps, (heard, g) -> {
            for (String id : realIds) {
                StorePlatforms.Platform p = StorePlatforms.get(id);
                String first = p.name.split(" ")[0].toLowerCase(Locale.ROOT);
                if (!heard.contains("key") && (heard.contains(first) || heard.contains(id) || (id.equals("woocommerce") && heard.contains("woo")))) {
                    chosen = id;
                    return p.name + " it is. Say next step.";
                }
            }
            return storeCommands(heard, g);
        });
        guide.start();
    }

    private String pick() {
        if (chosen != null) return chosen;
        for (String id : StorePlatforms.configuredIds(a)) if (!id.equals(StorePlatforms.PRACTICE)) return chosen = id;
        return chosen = "shopify";
    }

    private static String[] names(List<String> ids) {
        String[] n = new String[ids.size()];
        for (int i = 0; i < n.length; i++) n[i] = StorePlatforms.get(ids.get(i)).name;
        return n;
    }

    /** "Move my practice products to this store": pick, then one approval for the whole batch. */
    void movePractice() {
        String target = pick();
        if (!StorePlatforms.configured(a, target)) {
            new AlertDialog.Builder(a).setTitle("Connect a store first").setMessage("Save the keys for " + StorePlatforms.get(target).name + " first, then come back.")
                    .setPositiveButton("Open connection", (d, w) -> platformPage(StorePlatforms.get(target))).setNegativeButton("Later", null).show();
            return;
        }
        StoreConnector t = StorePlatforms.create(a, target);
        String cap = t.caps().get(StoreModels.Cap.CREATE_PRODUCT);
        List<StoreModels.Product> ps = new PracticeStore(a).listProducts(200);
        String[] names = new String[ps.size()];
        boolean[] on = new boolean[ps.size()];
        for (int i = 0; i < names.length; i++) { names[i] = ("planned".equals(ps.get(i).status) ? "\uD83D\uDCDD " : "") + ps.get(i).title; on[i] = "planned".equals(ps.get(i).status); }
        new AlertDialog.Builder(a).setTitle("Move to " + t.name()).setMultiChoiceItems(names, on, (d, w, c) -> on[w] = c)
                .setPositiveButton("Ask my approval", (d, w) -> {
                    JSONArray ids = new JSONArray();
                    StringBuilder list = new StringBuilder();
                    for (int i = 0; i < on.length; i++) if (on[i]) { ids.put(ps.get(i).id); list.append("\u2022 ").append(ps.get(i).title).append(" ").append(StoreModels.money(ps.get(i).price)).append("\n"); }
                    if (ids.length() == 0) return;
                    try {
                        long id = StorePolicy.queue(a, target, StorePolicy.K_PUBLISH, "Publish " + ids.length() + " product(s) to " + t.name(),
                                list + "\n" + t.name() + " support: " + cap, new JSONObject().put("product_ids", ids));
                        String msg = "Approval #" + id + " is waiting. Nothing is published until you approve it.";
                        toast(msg);
                        if (guide != null && guide.active()) guide.speakOnly(msg + " Say next step.");
                    } catch (Exception e) { toast(e.getMessage()); }
                }).setNegativeButton("Cancel", null).show();
        if (cap.startsWith("no")) toast(t.name() + ": " + cap);
    }

    // ===================================================================== Log and settings

    void logPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Action log", d);
        Ui.note(form, "Every action the agent tried, with the store's answer. \u2705 means the store confirmed it; \u274C means it didn't happen.");
        for (String s : StorePolicy.recentLog(a, 150)) Ui.note(form, s).setTextColor(0xFF222222);
    }

    void settingsPage() {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Agent settings", d);
        Ui.header(form, "Daily check");
        CheckBox on = new CheckBox(a);
        on.setText("Run the daily check every day");
        on.setChecked(StoreCycle.on(a));
        form.addView(on);
        Button time = Ui.pill(a, "Time: " + StoreCycle.when(a), BLUE);
        int[] hm = {StoreCycle.hour(a), StoreCycle.minute(a)};
        time.setOnClickListener(v -> new android.app.TimePickerDialog(a, (tp, h, m) -> { hm[0] = h; hm[1] = m; time.setText(String.format(Locale.US, "Time: %d:%02d", h, m)); },
                hm[0], hm[1], false).show());
        form.addView(Ui.buttonRow(a, time));
        Ui.header(form, "Approval rules");
        EditText th = Ui.field(form, "Ask me before price changes bigger than (%)", String.valueOf((int) StorePolicy.threshold(a)), false);
        EditText low = Ui.field(form, "Low stock warning at (units)", String.valueOf(prefs.getInt("store_low_stock", 5)), false);
        EditText late = Ui.field(form, "Flag orders not shipped after (days)", String.valueOf(prefs.getInt("store_late_days", 3)), false);
        Ui.header(form, "On its own");
        CheckBox reply = new CheckBox(a);
        reply.setText("Answer routine customer questions automatically (where the platform allows replies)");
        reply.setChecked(prefs.getBoolean("store_auto_reply", true));
        form.addView(reply);
        CheckBox imp = new CheckBox(a);
        imp.setText("Rewrite weak descriptions in the practice store");
        imp.setChecked(prefs.getBoolean("store_auto_improve", true));
        form.addView(imp);
        CheckBox impLive = new CheckBox(a);
        impLive.setText("Rewrite weak descriptions in my real store (up to 3 a day)");
        impLive.setChecked(prefs.getBoolean("store_auto_improve_live", false));
        form.addView(impLive);
        CheckBox voice = new CheckBox(a);
        voice.setText("Tell me out loud when approvals are waiting");
        voice.setChecked(prefs.getBoolean("store_voice_prompts", true));
        form.addView(voice);
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Save", GREEN, v -> {
            prefs.edit().putFloat("store_price_threshold", (float) Math.max(0, parse(th.getText().toString())))
                    .putInt("store_low_stock", (int) parse(low.getText().toString())).putInt("store_late_days", Math.max(1, (int) parse(late.getText().toString())))
                    .putBoolean("store_auto_reply", reply.isChecked()).putBoolean("store_auto_improve", imp.isChecked())
                    .putBoolean("store_auto_improve_live", impLive.isChecked()).putBoolean("store_voice_prompts", voice.isChecked()).apply();
            StoreCycle.setTime(a, on.isChecked(), hm[0], hm[1]);
            d[0].dismiss();
            toast("Saved. Daily check " + (on.isChecked() ? "at " + StoreCycle.when(a) : "off") + ".");
        })));
    }

    // ===================================================================== Small dialogs

    private void ask(String title, String value, boolean number, java.util.function.Consumer<String> then) {
        ui(() -> {
            EditText e = new EditText(a);
            e.setText(value);
            if (number) e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
            new AlertDialog.Builder(a).setTitle(title).setView(e).setPositiveButton("OK", (d, w) -> {
                String v = e.getText().toString().trim();
                if (!v.isEmpty()) then.accept(v);
            }).setNegativeButton("Cancel", null).show();
        });
    }

    private void confirmText(String title, String text, java.util.function.Consumer<String> then) {
        EditText e = new EditText(a);
        e.setText(text);
        e.setMinLines(5);
        new AlertDialog.Builder(a).setTitle(title).setView(e).setPositiveButton("Use it", (d, w) -> then.accept(e.getText().toString()))
                .setNegativeButton("Cancel", null).show();
    }

    // ===================================================================== Voice

    private void guideClose() { if (guide != null) guide.finish(); guide = null; }

    /** Commands that work in every store guide. */
    String storeCommands(String heard, SpokenGuide g) {
        if (heard.contains("report")) {
            if (heard.contains("run") || heard.contains("new")) { runCycle(false); return "Running the daily check now."; }
            return spokenReport(StoreCycle.latest(a));
        }
        if (heard.contains("key") && (heard.contains("how") || heard.contains("where") || heard.contains("get")))
            return StorePlatforms.keyHelp(heard);
        if (heard.contains("daily check") || heard.contains("daily cycle")) { runCycle(false); return "Running the daily check now."; }
        if (heard.contains("approv") && !heard.contains("approve it")) {
            int n = StorePolicy.pendingCount(a);
            if (n == 0) return "No approvals are waiting.";
            ui(() -> { guideClose(); voiceApprovals(); });
            return "";
        }
        if (heard.contains("open") && (heard.contains("with my ad") || heard.contains("my ad"))) {
            String app = heard.replaceAll(".*open (.*?) with.*", "$1").trim();
            work(() -> toast(links.shareLatestAd(app)));
            return "Sending your latest ad to " + app + ".";
        }
        return null;
    }

    void guideMe() {
        List<SpokenGuide.Step> steps = new ArrayList<>();
        StoreConnector s = store();
        steps.add(new SpokenGuide.Step("Welcome", (s.practice() ? "You're on the practice store. Nothing is real, so try anything. " : "You're on your live store, " + s.name() + ". ")
                + "I'll walk you through what I do. Say next step, or ask, read today's report, or how do I get my Shopify key."));
        steps.add(new SpokenGuide.Step("Daily check", "Every day at " + StoreCycle.when(a) + " I check the store, orders, payments, inventory, customer questions, sales, "
                + "problems and improvements, then write your report.", "Run it now with me", () -> runCycle(true)));
        steps.add(new SpokenGuide.Step("Approvals", "I never spend money, buy stock, refund, make big price changes, make supplier deals, touch funds or make legal "
                + "commitments without your yes. Those wait in the approval queue and I tell you.", "Review approvals", this::voiceApprovals));
        steps.add(new SpokenGuide.Step("Products", "I improve descriptions and categories on my own and find listings that are outdated or not selling.", "Open products", this::productsPage));
        steps.add(new SpokenGuide.Step("Orders", "I watch new orders, check they're paid before you ship, and flag late, canceled or suspicious ones.", "Open orders", this::ordersPage));
        steps.add(new SpokenGuide.Step("Customers", "I answer routine questions and send anything sensitive, like refunds or complaints, to you.", "Open messages", this::messagesPage));
        steps.add(new SpokenGuide.Step("Research", "Tell me a product idea and I'll research demand, prices and suppliers, and work out your margin.", "Open research", this::researchPage));
        steps.add(new SpokenGuide.Step("Marketing", "I write ads, CapCut video scripts, emails and social posts, and can send them to your apps.", "Open marketing", this::marketingPage));
        steps.add(new SpokenGuide.Step("Money", "I track sales, costs, your expenses and estimated profit, and warn you about anything unusual.", "Open finances", this::financePage));
        steps.add(new SpokenGuide.Step("Stock", "I warn you before things sell out and suggest how many to reorder from your cheapest supplier.", "Open inventory", this::inventoryPage));
        steps.add(new SpokenGuide.Step("Your own store", "When you're ready, I'll walk you through opening a real store and moving your products.", "Open my store", this::openMyStore));
        guideClose();
        guide = new SpokenGuide(a, "Store guide", steps, this::storeCommands);
        guide.start();
    }

    /** Spoken commands from the call (work without an AI key). His reply, or null. */
    String intercept(String h) {
        if (h.matches(".*\\b(read|what'?s|tell me)\\b.*\\b(today'?s|daily|store) report\\b.*")) return spokenReport(StoreCycle.latest(a));
        if (h.matches(".*\\bhow do i get my\\b.*\\bkey(s)?\\b.*")) return StorePlatforms.keyHelp(h);
        if (h.matches(".*\\bopen\\b.*\\bwith my ad\\b.*")) {
            String app = h.replaceAll(".*open (.*?) with my ad.*", "$1").trim();
            work(() -> toast(links.shareLatestAd(app)));
            return "Sending your latest ad to " + app + ". You finish it there.";
        }
        if (h.matches(".*\\b(open|show)\\b.*\\b(my store|store agent)\\b.*")) { ui(this::page); return "Here's your store."; }
        if (h.matches(".*\\b(open my store walkthrough|help me open a store|open a real store)\\b.*")) { ui(this::openMyStore); return "Let's open your store."; }
        if (h.matches(".*\\b(review|read|show)\\b.*\\bapprovals?\\b.*")) { ui(this::voiceApprovals); return ""; }
        return null;
    }

    // ===================================================================== AI tools

    void schema(JSONArray t) throws Exception {
        t.put(Tools.fn("store_status", "The user's online store agent: which store is active (Practice store or a real platform), pending approvals, and the latest daily report summary.",
                Tools.props(), (String[]) null));
        t.put(Tools.fn("store_open_page", "Open a store agent screen for the user.",
                Tools.props("page", Tools.str("hub, report, approvals, products, orders, messages, research, marketing, finances, inventory, connections, open my store, app links, log, settings")), "page"));
        t.put(Tools.fn("store_products", "List the store's products (title, price, stock, category, 30-day sales).", Tools.props(), (String[]) null));
        t.put(Tools.fn("store_update_product", "Change a product. Descriptions, titles and categories happen on their own; price changes over the owner's "
                        + "threshold and stock changes go to the approval queue. Say what happened from the result; never claim success it doesn't show.",
                Tools.props("product", Tools.str("Product id, SKU or name"), "description", Tools.str("New description, optional"), "category", Tools.str("New category, optional"),
                        "price", Tools.num("New price, optional"), "stock", Tools.num("New stock level, optional")), "product"));
        t.put(Tools.fn("store_orders", "Recent orders with flags (unpaid, late, canceled, possible fraud).", Tools.props(), (String[]) null));
        t.put(Tools.fn("store_messages", "Customer messages with their routine/sensitive classification.", Tools.props(), (String[]) null));
        t.put(Tools.fn("store_reply", "Reply to a routine customer message. Sensitive ones (refunds, complaints, legal, discounts) go to the owner's approval queue instead.",
                Tools.props("message_id", Tools.str("Message id from store_messages"), "text", Tools.str("The reply")), "message_id", "text"));
        t.put(Tools.fn("store_research", "Research a product idea (live web search when available).", Tools.props("query", Tools.str("Product or niche")), "query"));
        t.put(Tools.fn("store_margin", "Profit and margin per sale.", Tools.props("price", Tools.num("Selling price"), "cost", Tools.num("Unit cost"),
                "shipping", Tools.num("Shipping per order"), "platform", Tools.str("shopify, etsy, ebay, amazon, woocommerce, square, bigcommerce, wix, walmart"),
                "ad_cost", Tools.num("Ad cost per sale")), "price", "cost"));
        t.put(Tools.fn("store_marketing", "Write marketing and save it as a draft: ad copy, video script for CapCut, email campaign, or social posts.",
                Tools.props("kind", Tools.str("ad, script, email or social"), "product", Tools.str("Product name, optional")), "kind"));
        t.put(Tools.fn("store_finances", "Sales, costs, expenses and estimated profit for today, 7 days and 30 days, plus unusual activity.", Tools.props(), (String[]) null));
        t.put(Tools.fn("store_inventory", "Stock status and reorder suggestions.", Tools.props(), (String[]) null));
        t.put(Tools.fn("store_request_approval", "Put something in the owner's approval queue: refund, buy inventory, spend money, supplier agreement, funds or a legal "
                        + "commitment. Use this instead of doing any of those.",
                Tools.props("kind", Tools.str("refund, buy_inventory, spend_money, supplier_agreement, funds, legal_commitment"), "title", Tools.str("Short title"),
                        "details", Tools.str("What and why, with amounts"), "order_id", Tools.str("For refunds"), "amount", Tools.num("For refunds")), "kind", "title", "details"));
        t.put(Tools.fn("store_approvals", "List approvals waiting for the owner.", Tools.props(), (String[]) null));
        t.put(Tools.fn("store_decide", "Approve or deny an approval, only when the owner clearly said so for that exact item in this conversation.",
                Tools.props("id", Tools.num("Approval number"), "approve", Tools.bool("true to approve, false to deny"), "confirmed", Tools.bool("true only after the owner said yes/no to this item")),
                "id", "approve", "confirmed"));
        t.put(Tools.fn("store_run_daily_check", "Run the 9-step daily check now and return the report.", Tools.props(), (String[]) null));
        t.put(Tools.fn("store_key_help", "Explain where to get the API keys for a store platform.", Tools.props("platform", Tools.str("Platform name")), "platform"));
        t.put(Tools.fn("store_send_ad", "Send the latest saved ad (script and product pictures) to an app such as CapCut. Ask first, then call with confirmed=true.",
                Tools.props("app", Tools.str("App name or role, like CapCut or ads"), "confirmed", Tools.bool("True after the user said yes")), "confirmed"));
        t.put(Tools.fn("store_open_app", "Open a linked app by name or role (payment apps open only; the agent can't read balances or move money).",
                Tools.props("app", Tools.str("App name or role")), "app"));
    }

    /** Runs a store tool; null when the name isn't ours. Called on his tool thread. */
    String run(String name, JSONObject in) throws Exception {
        if (!name.startsWith("store_")) return null;
        StoreConnector s = store();
        String tag = s.practice() ? "[" + PracticeStore.LABEL + "] " : "[Live store " + s.name() + "] ";
        switch (name) {
            case "store_status": {
                String r = StoreCycle.latest(a);
                return tag + StorePolicy.pendingCount(a) + " approval(s) waiting. Daily check " + (StoreCycle.on(a) ? "at " + StoreCycle.when(a) : "off") + ". "
                        + (r == null ? "No report yet." : spokenReport(r));
            }
            case "store_open_page": { String p = in.optString("page"); ui(() -> open(p)); return "Opened " + p + "."; }
            case "store_products": {
                StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 31);
                JSONArray arr = new JSONArray();
                for (StoreModels.Product p : n.products) arr.put(p.json().put("sold_30d", n.sold(p)));
                return tag + Ui.clip(arr.toString(), 6000);
            }
            case "store_update_product": {
                StoreModels.Product p = StoreAgent.findProduct(s, in.getString("product"));
                StoreModels.ProductChange ch = new StoreModels.ProductChange();
                if (in.has("description")) ch.description = in.getString("description");
                if (in.has("category")) ch.category = in.getString("category");
                if (in.has("price")) ch.price = in.getDouble("price");
                if (in.has("stock")) ch.stock = in.getInt("stock");
                return tag + StoreAgent.agentChange(a, s, p, ch, "agent (voice)", "Asked in conversation");
            }
            case "store_orders": {
                StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 30);
                JSONArray arr = new JSONArray();
                for (StoreModels.Order o : n.orders.subList(0, Math.min(25, n.orders.size()))) arr.put(o.json());
                return tag + "Flags: " + StoreAgent.orderFlags(a, n) + "\nOrders: " + Ui.clip(arr.toString(), 5000);
            }
            case "store_messages": {
                JSONArray arr = new JSONArray();
                for (StoreModels.Message m : s.listMessages(30))
                    arr.put(new JSONObject().put("id", m.id).put("from", m.from).put("subject", m.subject).put("body", Ui.clip(m.body, 300))
                            .put("answered", m.answered).put("class", StoreAgent.classify(m)));
                return tag + arr;
            }
            case "store_reply": {
                StoreModels.Message m = null;
                for (StoreModels.Message x : s.listMessages(100)) if (x.id.equals(in.getString("message_id"))) m = x;
                if (m == null) return "No such message.";
                String kind = StoreAgent.classify(m);
                String text = in.getString("text");
                if (kind.startsWith("sensitive")) {
                    long id = StorePolicy.queue(a, s.id(), StorePolicy.K_ESCALATE, m.from + ": " + m.subject, "Why: " + kind + "\nDraft reply:\n" + text,
                            new JSONObject().put("message_id", m.id).put("from", m.from).put("draft", text));
                    return tag + "That message is sensitive (" + kind + "), so the reply is waiting for the owner's approval (#" + id + "). Not sent.";
                }
                StoreModels.Message fm = m;
                return tag + StorePolicy.attempt(a, s, "agent (voice)", "reply to customer", m.from, () -> s.reply(fm, text));
            }
            case "store_research": return StoreAgent.research(a, in.getString("query"));
            case "store_margin": {
                double[] fee = StoreAgent.platformFee(in.optString("platform", s.practice() ? "shopify" : s.id()));
                return StoreAgent.margin(in.getDouble("price"), in.getDouble("cost"), in.optDouble("shipping", 0), fee[0], fee[1], in.optDouble("ad_cost", 0));
            }
            case "store_marketing": {
                StoreModels.Product p = in.optString("product").isEmpty() ? null : StoreAgent.findProduct(s, in.optString("product"));
                String k = in.optString("kind", "ad");
                String kind = k.contains("script") ? "Video script for CapCut" : k.contains("email") ? "Email campaign" : k.contains("social") ? "Social posts" : "Ad copy";
                String text = StoreAgent.marketing(a, kind, p);
                StoreAgent.saveDraft(a, s.id(), k.contains("script") ? "ad script" : k.contains("email") ? "email" : k.contains("social") ? "social" : "ad",
                        p == null ? "" : p.id, kind + ": " + (p == null ? "store" : p.title), text, p == null ? null : p.images);
                return "Saved as a draft on the Marketing page:\n" + text;
            }
            case "store_finances": {
                StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 45);
                long now = System.currentTimeMillis() + 1;
                return tag + StoreAgent.money(a, n, StoreAgent.startOfDay(0), now).text("Today") + "\n" + StoreAgent.money(a, n, StoreAgent.startOfDay(6), now).text("7 days")
                        + "\n" + StoreAgent.money(a, n, StoreAgent.startOfDay(29), now).text("30 days") + "\nUnusual: " + StoreAgent.unusual(a, n);
            }
            case "store_inventory": {
                StoreAgent.Snapshot n = StoreAgent.snapshot(a, s, 31);
                StringBuilder sb = new StringBuilder(tag + StoreAgent.inventoryStatus(n));
                for (StoreAgent.Restock r : StoreAgent.restock(a, n)) sb.append("\n").append(r.text());
                return sb + "\nReordering needs the owner's approval (store_request_approval kind buy_inventory).";
            }
            case "store_request_approval": {
                String kind = in.getString("kind");
                JSONObject payload = new JSONObject().put("how", "complete it yourself with the business involved");
                if (StorePolicy.K_REFUND.equals(kind)) payload.put("order_id", in.optString("order_id")).put("amount", in.optDouble("amount", 0));
                long id = StorePolicy.queue(a, s.id(), kind, in.getString("title"), in.getString("details"), payload);
                return tag + "Queued for the owner's approval as #" + id + ". It has NOT been done.";
            }
            case "store_approvals": {
                StringBuilder sb = new StringBuilder();
                for (StorePolicy.Approval x : StorePolicy.list(a, true, 20)) sb.append(StorePolicy.describe(x)).append("\n\n");
                return sb.length() == 0 ? "No approvals waiting." : sb.toString();
            }
            case "store_decide": {
                if (!in.optBoolean("confirmed")) return "Not decided. Read the item to the owner and get a clear yes or no first.";
                long id = in.getLong("id");
                return in.optBoolean("approve") ? StorePolicy.approve(a, id) : StorePolicy.deny(a, id);
            }
            case "store_run_daily_check": return Ui.clip(StoreCycle.run(a, null).text, 5000);
            case "store_key_help": return StorePlatforms.keyHelp(in.optString("platform"));
            case "store_send_ad": {
                if (!in.optBoolean("confirmed")) return "Not sent. Ask first, then call again with confirmed=true.";
                return links.shareLatestAd(in.optString("app", ""));
            }
            case "store_open_app": return links.open(in.optString("app"));
            default: return null;
        }
    }

    String promptNote() {
        StoreConnector s = store();
        return " You also run the user's online store as an agent (" + (s.practice() ? "currently the Practice store: no real money or customers, say so" : "live store " + s.name())
                + "). Use the store_* tools. On your own you may update descriptions and categories, answer routine customer questions, write marketing, "
                + "analyze sales and prepare inventory recommendations. Never spend money, buy inventory, refund, make big price changes, agree with "
                + "suppliers, touch funds or make legal commitments: put those in the approval queue with store_request_approval. Only say something "
                + "was done when the tool result says Done. ";
    }

    void release() { guideClose(); bg.shutdownNow(); }
}
