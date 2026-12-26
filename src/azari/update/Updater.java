package azari.update;

import arc.Core;
import arc.files.Fi;
import arc.files.ZipFi;
import arc.func.Cons;
import arc.util.Http;
import arc.util.Log;
import arc.util.Time;
import arc.util.serialization.Jval;
import azari.AzariMod;

import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static mindustry.Vars.*;

/** Проверка релизов на GitHub и установка новой версии из игры. */
public class Updater {
    public static final String REPO = "Fifenya/Azari";
    private static final long PERIOD = 30 * 60 * 1000L;

    public String api = "https://api.github.com";
    public final String current;
    public volatile String latest = "";
    public volatile String notes = "";
    public volatile boolean busy;
    /** Получает null при успехе или текст ошибки. */
    public Cons<String> listener = e -> {};

    private volatile String url;
    private volatile String state = "";
    private long lastCheck;

    public Updater(String current) {
        this.current = current;
    }

    public boolean hasUpdate() {
        return url != null && compare(latest, current) > 0;
    }

    public String status() {
        return state.isEmpty() ? "" : Core.bundle.format("azari.update.state." + state, latest);
    }

    public void periodic() {
        if (Time.millis() - lastCheck > PERIOD) check();
    }

    public void check() {
        if (busy) return;
        lastCheck = Time.millis();
        state = "checking";
        Http.get(api + "/repos/" + REPO + "/releases/latest")
            .timeout(15000)
            .error(e -> {
                // нет сети или ещё нет ни одного релиза — игроку не мешаем
                Log.debug("[Azari] update check: @", e.toString());
                state = "error";
            })
            .submit(res -> {
                try {
                    Jval json = Jval.read(res.getResultAsString());
                    String found = null;
                    for (Jval asset : json.get("assets").asArray()) {
                        if (asset.getString("name").endsWith(".jar")) found = asset.getString("browser_download_url");
                    }
                    latest = strip(json.getString("tag_name"));
                    notes = json.getString("body", "");
                    url = found;
                    state = hasUpdate() ? "new" : "latest";
                } catch (Exception e) {
                    Log.err("[Azari] bad release answer", e);
                    state = "error";
                }
            });
    }

    public void install() {
        if (busy || !hasUpdate()) return;
        busy = true;
        Http.get(url)
            .timeout(60000)
            .error(e -> fail(e))
            .submit(res -> {
                byte[] bytes = res.getResult();
                Core.app.post(() -> apply(bytes));
            });
    }

    private void apply(byte[] bytes) {
        try {
            Fi file = tmpDirectory.child("Azari.jar");
            file.writeBytes(bytes);
            verify(file);
            // игра закроет загрузчик старого мода, поэтому всё нужное берём заранее
            preload();
            mods.importMod(file);
            file.delete();
            AzariMod.stopped = true;
            busy = false;
            listener.get(null);
        } catch (Throwable e) {
            fail(e);
        }
    }

    /** Проверяем файл ДО замены: иначе можно удалить рабочий мод и поставить битый. */
    private void verify(Fi file) throws Exception {
        ZipFi zip = new ZipFi(file);
        try {
            Fi meta = zip.child("mod.json");
            if (!meta.exists()) throw new Exception("no mod.json");
            Jval json = Jval.read(meta.readString());
            if (!json.getString("name", "").equals("azari")) throw new Exception("not Azari");
            int need = json.getInt("minGameVersion", 0);
            if (need > mindustry.core.Version.build && mindustry.core.Version.build > 0) throw new Exception("needs game v" + need);
            if (!zip.child("azari").child("AzariMod.class").exists()) throw new Exception("no classes");
            if (android && !zip.child("classes.dex").exists()) throw new Exception("no classes.dex (Android)");
        } finally {
            zip.delete();
        }
    }

    private void preload() throws Exception {
        if (android) return;
        var own = mods.getMod(AzariMod.class);
        ClassLoader loader = AzariMod.class.getClassLoader();
        try (ZipFile zip = new ZipFile(own.file.file())) {
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                String name = e.nextElement().getName();
                if (name.startsWith("azari/") && name.endsWith(".class")) {
                    Class.forName(name.substring(0, name.length() - 6).replace('/', '.'), true, loader);
                }
            }
        }
    }

    private void fail(Throwable e) {
        Log.err("[Azari] update failed", e);
        busy = false;
        String message = e.getMessage() == null ? e.toString() : e.getMessage();
        Core.app.post(() -> listener.get(message));
    }

    static String strip(String tag) {
        return tag.startsWith("v") || tag.startsWith("V") ? tag.substring(1) : tag;
    }

    /** Сравнивает версии вида 1.2.10: больше нуля, если a новее b. */
    public static int compare(String a, String b) {
        String[] x = strip(a).split("\\."), y = strip(b).split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int left = i < x.length ? number(x[i]) : 0, right = i < y.length ? number(y[i]) : 0;
            if (left != right) return Integer.compare(left, right);
        }
        return 0;
    }

    private static int number(String part) {
        String digits = part.replaceAll("^(\\d*).*", "$1");
        return digits.isEmpty() ? 0 : Integer.parseInt(digits);
    }
}
